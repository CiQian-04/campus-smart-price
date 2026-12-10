import json
import logging
import math
import os
from contextlib import asynccontextmanager
from pathlib import Path

from fastapi import FastAPI, HTTPException

from .features import CONDITION, FEATURES, QuoteInput, baseline, features, monotonic, similar

LOG = logging.getLogger(__name__)
MODEL_DIR = Path(os.environ.get("PRICING_MODEL_DIR", Path(__file__).resolve().parents[1] / "models"))
MODELS = ("point", "p10", "p50", "p90")
LABELS = {"condition_score": "成色", "original_price": "原价", "used_months": "使用时长",
          "cat_onsale_cnt": "在售数量", "cat_deal_cnt_30d": "近期成交", "accessories": "配件完整度",
          "in_warranty": "保修", "semester_phase": "学期阶段"}


def load_models():
    manifest = MODEL_DIR / "active.json"
    if not manifest.exists():
        return None
    import lightgbm as lgb

    metadata = json.loads(manifest.read_text(encoding="utf-8"))
    if tuple(metadata["features"]) != FEATURES:
        raise ValueError("模型特征与服务不匹配，请使用当前训练脚本重训")
    version = metadata["version"]
    if not version.isalnum() and not version.replace("-", "").isalnum():
        raise ValueError("无效模型版本")
    models = {
        name: lgb.Booster(model_str=(MODEL_DIR / f"{version}-{name}.txt").read_text(encoding="utf-8"))
        for name in MODELS
    }
    example = list(features(QuoteInput(category_id=1, original_price=100, condition_lvl=3)).values())
    for model in models.values():
        model.predict([example], num_threads=1)
    return metadata, models


@asynccontextmanager
async def lifespan(app):
    try:
        app.state.model = load_models()
    except Exception:
        LOG.exception("模型加载失败")
        app.state.model = None
    yield


app = FastAPI(title="Campus Smart Pricing", lifespan=lifespan)


@app.get("/health")
def health():
    current = app.state.model
    return {"status": "ok", "modelVersion": current[0]["version"] if current else None}


@app.post("/reload")
def reload_model():
    try:
        candidate = load_models()
    except Exception as exc:
        LOG.exception("模型重载失败")
        raise HTTPException(422, "无法加载模型") from exc
    if candidate is None:
        raise HTTPException(404, "未找到模型")
    app.state.model = candidate
    return health()


def factor(name, change):
    return {"name": name, "direction": "up" if change > 0 else "down" if change < 0 else "neutral",
            "impact": f"{change:+.1%}"}


def summary(prices, source, version, reasons, matches, **extra):
    low, mid, high = map(lambda p: round(max(.01, p), 2), prices)
    return {"p10": low, "p50": mid, "p90": high, "source": source, "model_version": version,
            "reasons": reasons, "similar_items": matches, **extra}


@app.post("/api/v1/quote")
@app.post("/predict")
def predict(r: QuoteInput):
    try:
        expected = baseline(r)
    except ValueError as exc:
        raise HTTPException(422, str(exc)) from exc
    matches = similar(r, expected)
    current = app.state.model
    fallback_reason = "尚无可用的训练模型"
    if current:
        metadata, models = current
        try:
            values = list(features(r).values())
            outputs = {name: math.expm1(float(model.predict([values], num_threads=1)[0])) for name, model in models.items()}
            midpoint = (outputs["point"] + outputs["p50"]) / 2
            contributions = models["point"].predict([values], pred_contrib=True, num_threads=1)[0][:-1]
            ranked = sorted(zip(FEATURES, contributions), key=lambda entry: abs(entry[1]), reverse=True)
            reasons = [factor(LABELS.get(name, name), math.expm1(float(effect))) for name, effect in ranked if effect][:3]
            return summary(monotonic(outputs["p10"], midpoint, outputs["p90"]), "model", metadata["version"], reasons, matches,
                           sample_size=metadata.get("sample_size", 0), metrics=metadata.get("metrics", {}))
        except Exception:
            LOG.exception("模型推理失败")
            fallback_reason = "模型推理失败"
    reasons = [factor("成色折价", CONDITION[r.condition_lvl - 1] / CONDITION[0] - 1)]
    if len(matches) >= 3:
        import numpy as np

        sorted_matches = sorted(matches, key=lambda row: row["price"])
        prices = [row["price"] for row in sorted_matches]
        halfway = sum(row["similarity"] for row in sorted_matches)/2
        mid = prices[-1]
        for match in sorted_matches:
            halfway -= match["similarity"]
            if halfway <= 0:
                mid = match["price"]
                break
        low, high = np.quantile(prices,[.25,.75])
        return summary((min(low,mid),mid,max(mid,high)), "similar", None, reasons, matches, fallback_reason=fallback_reason)
    if r.original_price is not None:
        reasons.append(factor("使用时长折旧", expected / (r.original_price * CONDITION[r.condition_lvl-1]) - 1))
    return summary((.7*expected,expected,1.3*expected), "baseline", None, reasons, matches, fallback_reason=fallback_reason)


@app.post("/predict/batch")
def batch(rows: list[QuoteInput]):
    return [predict(row) for row in rows]


@app.post("/similar")
def similar_items(r: QuoteInput):
    return predict(r)["similar_items"]
