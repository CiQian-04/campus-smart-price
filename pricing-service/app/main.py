import json
import logging
import math
import os
from contextlib import asynccontextmanager
from pathlib import Path

from fastapi import FastAPI, HTTPException, Request

from .features import (CONDITION, FEATURES, FEATURE_VERSION, PRICING_POLICY, QuoteInput,
                       baseline, cap_at_original_price, comparable_price, features, model_intervals, similar, usage_factor)
from .quality import rejection_reasons

LOG = logging.getLogger(__name__)
MODEL_DIR = Path(os.environ.get("PRICING_MODEL_DIR", Path(__file__).resolve().parents[1] / "models"))
ALLOW_DEMO = os.environ.get("PRICING_ALLOW_DEMO_MODEL") == "1"
MODELS = ("point", "p10", "p50", "p90")
LABELS = {
    "category_id": "商品品类", "brand_tier": "品牌层级", "original_price": "原价",
    "original_price_missing": "原价是否缺失", "used_months": "使用时长", "used_ratio": "使用时长占类目寿命比例",
    "accessories": "配件完整度", "in_warranty": "保修状态", "condition_score": "商品成色",
    "desc_wear_score": "描述中的磨损程度", "desc_len": "描述长度", "has_photo": "是否有商品照片",
    "img_wear_score": "图像磨损程度", "cat_p25_price": "同品类成交价下四分位", "cat_p75_price": "同品类成交价上四分位",
    "cat_onsale_cnt": "在售数量", "cat_deal_cnt_30d": "近期成交量", "supply_demand_ratio": "供需比",
    "semester_phase": "学期阶段", "publish_month": "发布月份", "title_len": "标题长度",
    "desc_digit_ratio": "描述中数字占比", "desc_wear_terms": "磨损描述词数量", "market_spread": "同品类成交价跨度",
    "market_median_ratio": "原价与品类成交中位数之比", "photo_wear_missing": "缺少图像磨损数据",
}


def load_models(candidate_path=None):
    demo = ALLOW_DEMO and (MODEL_DIR / "demo.json").exists()
    manifest = MODEL_DIR / ("demo.json" if demo else "active.json")
    if candidate_path is not None:
        manifest = candidate_path
    if not manifest.exists():
        return None
    metadata = json.loads(manifest.read_text(encoding="utf-8"))
    if metadata.get("target","price") not in {"price","retention_pct"}:
        raise ValueError("无法识别的模型预测目标")
    gate = metadata.get("quality_gate", {})
    if not demo and (not gate.get("passed") or not gate.get("eligible_categories") or not metadata.get("training_sources", {}).get("real")):
        LOG.warning("event=pricing_manifest_not_approved")
        return None
    if metadata.get("pricing_policy") != PRICING_POLICY:
        LOG.warning("event=pricing_manifest_needs_policy_evaluation")
        return None
    if not demo:
        for category in gate["eligible_categories"]:
            stats = gate["per_category"][str(category)]
            if rejection_reasons(stats["real_train"],stats["real_test"],metadata["annotation_quality"]):
                raise ValueError(f"品类 {category} 的质量报告不满足生产门槛")
    if metadata.get("feature_version") != FEATURE_VERSION or tuple(metadata["features"]) != FEATURES:
        raise ValueError("模型特征与服务不匹配，请使用当前训练脚本重训")
    import lightgbm as lgb

    version = metadata["version"]
    if not version.isalnum() and not version.replace("-", "").isalnum():
        raise ValueError("无效模型版本")
    models = {
        name: lgb.Booster(model_str=(MODEL_DIR / f"{version}-{name}.txt").read_text(encoding="utf-8"))
        for name in MODELS
    }
    example = list(features(QuoteInput(category_id=1, original_price=100, condition_lvl=3)).values())
    for model in models.values():
        if tuple(model.feature_name()) != FEATURES:
            raise ValueError("LightGBM 模型列名与特征定义不一致")
        model.predict([example], num_threads=1)
    return metadata, models, demo


@asynccontextmanager
async def lifespan(app):
    try:
        app.state.model = load_models()
        app.state.load_error = False
    except Exception:
        LOG.exception("event=model_load_failed")
        app.state.model = None
        app.state.load_error = True
    app.state.last_reload_failed = False
    yield


app = FastAPI(title="Campus Smart Pricing", lifespan=lifespan)


@app.get("/health")
def health():
    current = app.state.model
    return {"status": "ok", "modelVersion": current[0]["version"] if current else None,
            "modelStatus": "ready" if current else "load_error" if app.state.load_error else "baseline",
            "lastReloadFailed": app.state.last_reload_failed, "featureVersion": FEATURE_VERSION,
            "demoModel": bool(current and current[2])}


@app.get("/versions")
def versions():
    rows=[]
    for path in sorted(MODEL_DIR.glob("v*.json"),reverse=True):
        try:
            meta=json.loads(path.read_text(encoding="utf-8"))
            if path.stem!=meta["version"]:
                continue
            rows.append({"version":path.stem,"sample_size":meta["sample_size"],
                         "summary":meta["metrics"],"trained_at":meta.get("trained_at"),
                         "sources":meta.get("training_sources"),"passed":meta.get("quality_gate",{}).get("passed",False)})
        except (KeyError,ValueError,OSError):
            LOG.warning("event=invalid_manifest")
    return rows


@app.get("/evaluation")
def evaluation():
    current = app.state.model
    if not current:
        return {"available": False}
    metadata, _, demo = current
    return {"available": True, "demo": demo, "version": metadata["version"],
            "sources": metadata.get("splits", {}).get("test", {}).get("sources", {}),
            "experiments": metadata.get("experiments"), "curve": metadata.get("training_curve"), "examples": metadata.get("examples", []),
            "categories": metadata.get("per_category_metrics", {}), "metrics": metadata.get("metrics", {})}


@app.post("/reload")
def reload_model():
    try:
        candidate = load_models()
    except Exception as exc:
        LOG.exception("event=model_reload_failed")
        app.state.last_reload_failed = True
        raise HTTPException(422, "无法加载模型") from exc
    if candidate is None:
        app.state.last_reload_failed = True
        raise HTTPException(404, "未找到获准加载的模型")
    app.state.model = candidate
    app.state.load_error = False
    app.state.last_reload_failed = False
    return health()


def factor(name, change):
    return {"name": name, "direction": "up" if change > 0 else "down" if change < 0 else "neutral",
            "impact": f"{change:+.1%}"}


def summary(prices, source, version, reasons, matches, *, original_price, age_factor=1.0, **extra):
    rounded = tuple(round(max(.01, p), 2) for p in prices)
    low, mid, high = capped = cap_at_original_price(rounded, original_price, age_factor)
    if capped != rounded:
        extra["originalPriceCapApplied"] = True
    return {"p10": low, "p50": mid, "p90": high, "source": source, "model_version": version,
            "feature_version": FEATURE_VERSION, "reasons": reasons, "similar_items": matches, **extra}


def predict(r: QuoteInput, trace_id=""):
    try:
        unused = r.model_copy(update={"condition_lvl": 1, "used_months": 0})
        reference = baseline(unused)
    except ValueError as exc:
        raise HTTPException(422, str(exc)) from exc
    grade = r.condition_lvl - 1
    condition_ratio = CONDITION[grade] / CONDITION[0]
    age_factor = usage_factor(r.category_id, r.used_months)
    expected = baseline(r)
    matches = similar(r, reference)
    reference_months = 0 if r.original_price is not None or len(matches) >= 3 else r.category_median_used_months
    adjustment = usage_factor(r.category_id, r.used_months - reference_months) - 1
    context = {"conditionLevel": r.condition_lvl, "usedMonths": r.used_months,
               "usageReferenceMonths": reference_months, "usageAdjustment": adjustment, "categoryMedian": r.category_median,
               "categoryP25": r.cat_p25_price or None, "categoryP75": r.cat_p75_price or None,
               "similarCount": len(matches)}
    vector = features(r)
    audit_fields = {"pricingContext": context,
                    "model_features": {name: value if math.isfinite(value) else None for name,value in vector.items()}}
    current = app.state.model
    fallback_reason = "尚无可用的训练模型"
    service_error = None
    if app.state.load_error:
        fallback_reason = "模型加载失败，已采用备用定价"
        service_error = "MODEL_LOAD_FAILED"
    model_category=r.category_id
    supported=False
    if current:
        metadata, _, demo = current
        if demo:
            categories=metadata.get("training_categories") or metadata.get("per_category_metrics",{})
            eligible={int(k) for k,v in categories.items() if isinstance(v,int) and v>=50}
        else:
            eligible=set(metadata["quality_gate"]["eligible_categories"])
        if model_category not in eligible and r.parent_category_id in eligible:
            model_category=r.parent_category_id
            context["parentModelCategory"]=model_category
        supported=model_category in eligible
        if metadata.get("target")=="retention_pct" and r.original_price is None:
            supported=False
            fallback_reason="保值率模型需要原价，已按市场参考价估算"
        elif not supported:
            fallback_reason="该品类样本不足或模型评估未达标，已采用备用定价"
    if current and supported:
        metadata, models, demo = current
        try:
            model_vector = dict(vector, category_id=model_category, used_months=0, used_ratio=0)
            comparisons = [list(dict(model_vector, condition_score=score).values()) for score in CONDITION]
            margin = float(metadata.get("calibration", {}).get("log_margin", 0))
            scale=age_factor*(r.original_price/100 if metadata.get("target")=="retention_pct" else 1)
            interval = model_intervals(models, comparisons, [scale], margin)[0, grade]
            contributions = models["point"].predict([comparisons[grade]], pred_contrib=True, num_threads=1)[0][:-1]
            ranked = sorted(zip(FEATURES, contributions), key=lambda entry: abs(entry[1]), reverse=True)
            reasons = [factor(LABELS[name], math.expm1(float(effect))) for name, effect in ranked if effect][:3]
            return summary(interval, "model", metadata["version"], reasons, matches,
                           original_price=r.original_price, age_factor=age_factor,
                           sample_size=metadata.get("sample_size", 0), metrics=metadata.get("metrics", {}),
                           model_audit={key: metadata[key] for key in ("dataset", "annotation_quality", "splits",
                                                                         "per_category_metrics", "quality_gate", "feature_version")}
                                       | {"trained_at":metadata.get("trained_at"),"pricing_policy": PRICING_POLICY,"target":metadata.get("target","price")},
                           demoModel=demo,
                           pricingContext=dict(context, usageReferenceMonths=0, usageAdjustment=age_factor - 1),
                           model_features=dict(audit_fields["model_features"], category_id=model_category, used_months=0, used_ratio=0))
        except Exception:
            LOG.exception("event=model_inference_failed traceId=%s version=%s category=%s", trace_id, metadata.get("version"), r.category_id)
            fallback_reason = "模型推理失败，已采用备用定价"
            service_error = "MODEL_INFERENCE_FAILED"
    reasons = [factor("成色折价", condition_ratio - 1)]
    reasons.append(factor("使用时长调整", adjustment))
    fallback = {"fallback_reason": fallback_reason, **audit_fields}
    if service_error:
        fallback["serviceError"] = service_error
    if len(matches) >= 3:
        import numpy as np

        normalized = [(comparable_price(row, r.category_id), row["similarity"]) for row in matches]
        normalized.sort(key=lambda entry: entry[0])
        prices = [price * condition_ratio * age_factor for price, _ in normalized]
        halfway = sum(similarity for _, similarity in normalized) / 2
        mid = prices[-1]
        for (_, similarity), price in zip(normalized, prices):
            halfway -= similarity
            if halfway <= 0:
                mid = price
                break
        low, high = np.quantile(prices,[.25,.75])
        return summary((min(low,mid),mid,max(mid,high)), "similar", None, reasons, matches,
                       original_price=r.original_price, **fallback)
    return summary((.7*expected,expected,1.3*expected), "baseline", None, reasons, matches,
                   original_price=r.original_price, **fallback)


@app.post("/api/v1/quote")
@app.post("/predict")
def quote(r: QuoteInput, request: Request):
    return predict(r, request.headers.get("X-Trace-Id", "")[:64])


@app.post("/predict/batch")
def batch(rows: list[QuoteInput]):
    return [predict(row) for row in rows]


@app.post("/similar")
def similar_items(r: QuoteInput):
    return predict(r)["similar_items"]
