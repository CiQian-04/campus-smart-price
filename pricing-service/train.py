import argparse
import hashlib
import json
import math
from collections import Counter
from datetime import datetime, timezone
from pathlib import Path

import lightgbm as lgb
import numpy as np
import pandas as pd
from pydantic import ValidationError

from app.features import (CONDITION, FEATURES, FEATURE_VERSION, PRICING_POLICY, QuoteInput,
                          baseline, cap_at_original_price, features, model_intervals, usage_factor)
from app.quality import THRESHOLDS, rejection_reasons

ALIASES = {"真实成交": "real", "问卷": "survey", "模拟": "synthetic"}
WEIGHTS = {"real": 1., "survey": .8, "synthetic": .4, "unverified": 1.}


def local_timestamp(value):
    stamp = pd.Timestamp(value)
    if pd.isna(stamp):
        raise ValueError("缺少时间")
    return stamp.tz_localize("Asia/Shanghai") if stamp.tzinfo is None else stamp.tz_convert("Asia/Shanghai")


def clean(path, dataset_version):
    incoming = pd.read_csv(path)
    required = {"published_at", "deal_price", "category_id", "condition_lvl"}
    if not required.issubset(incoming.columns):
        raise ValueError(f"CSV 缺少字段 {sorted(required - set(incoming.columns))}")
    legacy = incoming.drop_duplicates()
    dropped = Counter(duplicate_row=len(incoming)-len(legacy))
    seen, clean_rows, x = set(), [], []
    for row in legacy.to_dict("records"):
        try:
            published = local_timestamp(row["published_at"])
            if pd.notna(row.get("feature_as_of")) and local_timestamp(row["feature_as_of"]) > published:
                dropped["future_feature"] += 1
                continue
        except (TypeError, ValueError, OverflowError):
            dropped["invalid_timestamp"] += 1
            continue
        try:
            price = float(row["deal_price"])
            if not math.isfinite(price) or not 0 < price <= 99_999:
                raise ValueError()
        except (TypeError, ValueError):
            dropped["invalid_deal_price"] += 1
            continue
        source = str(row.get("sample_source", "unverified")).strip().lower()
        source = ALIASES.get(source, source)
        if source not in WEIGHTS:
            dropped["invalid_source"] += 1
            continue
        sample_id = row.get("sample_id")
        unique_key = (source, str(sample_id)) if pd.notna(sample_id) else None
        if unique_key and unique_key in seen:
            dropped["duplicate_sample_id"] += 1
            continue
        raw = {key: value for key, value in row.items()
               if key in QuoteInput.model_fields and key != "candidates" and pd.notna(value)}
        raw["publish_month"] = published.month
        try:
            quote = QuoteInput.model_validate(raw)
        except ValidationError:
            dropped["invalid_feature"] += 1
            continue
        if quote.original_price is None and quote.category_median is None:
            dropped["missing_price_anchor"] += 1
            continue
        if unique_key:
            seen.add(unique_key)
        clean_rows.append((published, source, quote.category_id, price, round(baseline(quote),2), quote.title+" "+quote.description))
        x.append(features(quote))
    clean_data = pd.DataFrame(clean_rows, columns=["date", "source", "category", "price", "baseline", "text"])
    order = clean_data.sort_values("date", kind="stable").index
    clean_data = clean_data.loc[order].reset_index(drop=True)
    x = pd.DataFrame(x, columns=FEATURES).loc[order].reset_index(drop=True)
    digest = hashlib.sha256(path.read_bytes()).hexdigest()
    lineage = {"version": dataset_version or f"sha256:{digest[:12]}", "sha256": digest,
               "raw_count": len(incoming), "retained_count": len(clean_data), "dropped": dict(dropped),
               "cleaning": "v2: 去重、校验时间与行情截止点、正成交价、来源、特征及原价依据",
               "start": str(clean_data.date.min()), "end": str(clean_data.date.max()),
               "counts_by_source": counts(clean_data.source)}
    return clean_data, x, lineage


def counts(values):
    return {str(key): int(count) for key, count in values.value_counts().items()}


def split(data):
    dates = data.date.drop_duplicates().tolist()
    if len(dates) < 4 or len(data) < 12:
        raise ValueError("清洗后至少需要 12 条样本及 4 个不同发布时间")
    after_eight_months = [d for d in dates if d >= dates[0] + pd.DateOffset(months=8)]
    dates_out = after_eight_months if len(after_eight_months) >= 3 else dates[max(1,min(len(dates)-3,len(dates)*2//3)):]
    test_start = dates_out[max(2,len(dates_out)//2)]
    validation_start = dates_out[0]
    before_test = [d for d in dates_out if d < test_start]
    calibration_start = before_test[max(1,len(before_test)//2)]
    return {
        "train": (data.date < validation_start).to_numpy(),
        "validation": ((data.date >= validation_start) & (data.date < calibration_start)).to_numpy(),
        "calibration": ((data.date >= calibration_start) & (data.date < test_start)).to_numpy(),
        "test": (data.date >= test_start).to_numpy(),
    }


def describe_splits(data, masks):
    return {name: {"count": int(mask.sum()), "start": str(data.date[mask].min()),
                   "end": str(data.date[mask].max()), "sources": counts(data.source[mask])} for name,mask in masks.items()}


def fit_models(x, y, weights, masks):
    train, validation = masks["train"], masks["validation"]
    reference = x.assign(used_months=0, used_ratio=0)
    models = {}
    for name, alpha in [("point", None), ("p10", .1), ("p50", .5), ("p90", .9)]:
        params = {"objective": "regression"} if alpha is None else {"objective": "quantile", "alpha": alpha}
        if alpha is None:
            params["monotone_constraints"] = [int(feature == "condition_score") for feature in FEATURES]
        model = lgb.LGBMRegressor(**params, n_estimators=800, learning_rate=.05, num_leaves=31, max_depth=6,
                                  min_child_samples=20, colsample_bytree=.8, subsample=.8, subsample_freq=5,
                                  reg_lambda=1., verbosity=-1, n_jobs=2)
        model.fit(reference.loc[train], y[train], sample_weight=weights[train],
                  eval_set=[(reference.loc[validation], y[validation])], eval_sample_weight=[weights[validation]],
                  callbacks=[lgb.early_stopping(50, verbose=False)])
        models[name] = model
    return models


def predict(models, x, log_margin=0.0, retention=False):
    comparisons = x.loc[x.index.repeat(len(CONDITION))].assign(
        condition_score=np.tile(CONDITION, len(x)), used_months=0, used_ratio=0)
    grade = x["condition_score"].map({score: i for i, score in enumerate(CONDITION)}).to_numpy()
    factors = age_factors(x)
    scale = factors * (x["original_price"].to_numpy()/100 if retention else 1)
    intervals = model_intervals(models, comparisons, scale, log_margin)[np.arange(len(x)), grade]
    originals = x["original_price"].where(x["original_price_missing"] == 0)
    return np.asarray([cap_at_original_price(prices, None if pd.isna(original) else original, factor)
                       for prices, original, factor in zip(intervals, originals, factors)])


def age_factors(x):
    return np.array([usage_factor(category, months) for category, months in zip(x["category_id"], x["used_months"])])


def mape(error, actual):
    valid = actual >= 5
    return float((error[valid]/actual[valid]).mean()) if valid.any() else None


def evaluate(values, actual):
    if not len(actual):
        return {"count": 0}
    low, mid, high = np.asarray(values).T
    error = abs(actual-mid)
    width = high-low
    return {"count": len(actual), "mae": float(error.mean()), "rmse": float(np.sqrt(np.mean(error**2))),
            "mape": mape(error,actual), "mape_count": int((actual>=5).sum()),
            "width_ratio": float(width.mean()/mid.mean()) if mid.mean()>0 else None, "picp": float(((actual>=low)&(actual<=high)).mean()),
            "avg_width": float(width.mean()), "avg_relative_width": float((width/actual).mean())}


def compare_baseline(values, test):
    actual=test.price.to_numpy()
    metrics=evaluate(values,actual)
    error=np.abs(actual-test.baseline.to_numpy())
    metrics.update(baseline_mape=mape(error,actual),baseline_mae=float(error.mean()))
    return metrics


def annotation_quality(path):
    if path is None:
        return {"status": "not_provided"}
    values = json.loads(path.read_text(encoding="utf-8-sig"))
    score = float(values["agreement"])
    reviewed = int(values["reviewed"])
    method = str(values["method"]).strip()
    if not 0 <= score <= 1 or reviewed <= 0 or not method:
        raise ValueError("成色标注报告需提供有效的 method、reviewed 和 agreement")
    return {"status": "reported", "method": method, "reviewed": reviewed, "agreement": score}


def production_gate(train, test, values, annotation):
    eligible, rows = [], {}
    thresholds = THRESHOLDS
    for category in sorted(set(train.category) | set(test.category)):
        real_train = int(((train.category==category)&(train.source=="real")).sum())
        selection = ((test.category==category)&(test.source=="real")).to_numpy()
        quality = evaluate(values[selection], test.price.to_numpy()[selection])
        reasons = rejection_reasons(real_train,quality,annotation)
        if not reasons:
            eligible.append(int(category))
        rows[str(category)] = {"real_train":real_train, "real_test":quality, "reasons":reasons, "passed":not reasons}
    return {"passed": bool(eligible), "eligible_categories": eligible, "per_category": rows, "thresholds": thresholds}


def experiments(data, x, masks, metrics, categories):
    """Independent, chronological ablations. Learn the vocabulary only on training rows."""
    from sklearn.feature_extraction.text import TfidfVectorizer
    from sklearn.decomposition import TruncatedSVD
    train, valid, test = (masks[k] for k in ("train","validation","test"))
    y = data.price.to_numpy()
    results = {"E1": {"mae":metrics["baseline_mae"],"mape":metrics["baseline_mape"]}}
    design = x.iloc[:, :9].copy()
    def score():
        model = lgb.LGBMRegressor(n_estimators=500,learning_rate=.05,max_depth=6,n_jobs=2,verbosity=-1,random_state=42)
        model.fit(design.loc[train],np.log1p(y[train]),sample_weight=data.source[train].map(WEIGHTS),
                  eval_set=[(design.loc[valid],np.log1p(y[valid]))],callbacks=[lgb.early_stopping(40,verbose=False)])
        error = abs(y[test]-np.maximum(.01,np.expm1(model.predict(design.loc[test]))))
        return {"mae":float(error.mean()),"mape":mape(error,y[test]),"features":design.shape[1]}
    results["E2"]=score()
    vectorizer=TfidfVectorizer(analyzer="char",ngram_range=(1,2),max_features=4096)
    if data.text[train].str.strip().ne("").any():
        text=vectorizer.fit_transform(data.text[train])
        rank=min(32,min(text.shape)-1)
        if rank>0:
            svd=TruncatedSVD(rank,random_state=42).fit(text)
            design=design.join(pd.DataFrame(svd.transform(vectorizer.transform(data.text))).add_prefix("text_"))
            results["E3"]=score()
    results.setdefault("E3",{"skipped":"缺少可用于降维的文本"})
    if x.img_wear_score[train].notna().any() and x.img_wear_score[test].notna().any():
        design=design.join(x[["img_wear_score","photo_wear_missing"]])
        results["E4"]=score()
    else:
        results["E4"]={"skipped":"未提供训练和测试图像磨损评分"}
    design=design.join(x[["cat_p25_price","cat_p75_price","cat_onsale_cnt","cat_deal_cnt_30d",
                          "supply_demand_ratio","semester_phase","publish_month","market_spread","market_median_ratio"]])
    results["E5"]=score()
    results["E6"]=metrics
    results["E7"]=categories
    return results


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--data", type=Path, default=Path("data/deals.csv"))
    parser.add_argument("--out", type=Path, default=Path("models"))
    parser.add_argument("--dataset-version")
    parser.add_argument("--experiments", action="store_true")
    parser.add_argument("--annotation-report", type=Path)
    parser.add_argument("--retention", action="store_true", help="按原价百分比建模，要求每条样本均含原价")
    action = parser.add_mutually_exclusive_group()
    action.add_argument("--activate", action="store_true")
    action.add_argument("--activate-demo", action="store_true")
    args = parser.parse_args()
    data, x, lineage = clean(args.data,args.dataset_version)
    annotation = annotation_quality(args.annotation_report)
    masks = split(data)
    y = np.log1p(data.price.to_numpy())
    if args.retention and x.original_price_missing.any():
        raise ValueError("保值率训练需要原价")
    scale=age_factors(x)*(x.original_price.to_numpy()/100 if args.retention else 1)
    unused_reference_target = np.log1p(data.price.to_numpy() / scale)
    models = fit_models(x,unused_reference_target,data.source.map(WEIGHTS).to_numpy(),masks)

    calibration = masks["calibration"]
    # Prefer actual transactions for calibration when the calibration window has enough of them.
    real_calibration = calibration & (data.source=="real").to_numpy()
    if real_calibration.sum() >= 9:
        calibration = real_calibration
    calibration_count = int(calibration.sum())
    margin = 0.0
    if calibration_count >= 9:
        ranges = predict(models,x.loc[calibration],retention=args.retention)
        residuals = np.maximum.reduce([np.log1p(ranges[:, 0])-y[calibration],
                                       y[calibration]-np.log1p(ranges[:, 2]),np.zeros(calibration_count)])
        rank = min(calibration_count, math.ceil((calibration_count+1)*THRESHOLDS["picp_min"]))
        margin = float(np.sort(residuals)[rank-1])

    # First use of the final holdout, after fitting, early stopping and calibration.
    test = data.loc[masks["test"]].reset_index(drop=True)
    uncalibrated_test = predict(models,x.loc[masks["test"]],retention=args.retention)
    values = predict(models,x.loc[masks["test"]],margin,args.retention) if margin else uncalibrated_test
    metrics = compare_baseline(values,test)
    metrics["uncalibrated_picp"] = evaluate(uncalibrated_test,test.price.to_numpy())["picp"]
    per_category = {}
    for category in sorted(test.category.unique()):
        selected = (test.category==category).to_numpy()
        per_category[str(category)] = compare_baseline(values[selected],test.loc[selected])
    gate = production_gate(data.loc[masks["train"]],test,values,annotation)

    out = args.out
    out.mkdir(parents=True,exist_ok=True)
    now = datetime.now(timezone.utc)
    version = now.strftime("v%Y%m%d-%H%M%S-%f")
    manifest = {"version":version,"trained_at":now.isoformat(),"features":FEATURES,"feature_version":FEATURE_VERSION,
                "pricing_policy":PRICING_POLICY,"target":"retention_pct" if args.retention else "price",
                "training_categories":counts(data.category[masks["train"]]),
                "dataset":lineage,"annotation_quality":annotation,"sample_size":int(masks["train"].sum()),
                "training_sources":counts(data.source[masks["train"]]),"splits":describe_splits(data,masks),
                "metrics":metrics,"per_category_metrics":per_category,"quality_gate":gate,
                "calibration":{"log_margin":margin,"sample_size":calibration_count,"sources":counts(data.source[calibration])}}
    if args.experiments:
        manifest["experiments"]=experiments(data,x,masks,metrics,per_category)
    point = models["point"]
    losses = point.evals_result_["valid_0"]["l2"]
    manifest["training_curve"] = {"loss": losses, "best": point.best_iteration_}
    # Use evenly spaced examples for display. Metrics above use the entire holdout.
    indices = np.linspace(0, len(test)-1, min(80, len(test)), dtype=int)
    manifest["examples"] = [
        {"category": int(test.category.iloc[i]), "actual": round(float(test.price.iloc[i]), 2),
         "predicted": round(float(values[i, 1]), 2)} for i in indices
    ]
    for name,model in models.items():
        (out / f"{version}-{name}.txt").write_text(model.booster_.model_to_string(),encoding="utf-8")
    candidate = out / f"{version}.json"
    encoded = json.dumps(manifest,indent=2,ensure_ascii=False,allow_nan=False)
    candidate.write_text(encoded,encoding="utf-8")
    print(json.dumps({"candidate":str(candidate),"metrics":metrics,"eligible_categories":gate["eligible_categories"]},
                     ensure_ascii=False,indent=2))
    target = None
    if args.activate:
        if not gate["passed"]:
            raise SystemExit("候选模型未达到生产激活门槛，当前模型保持不变")
        target = out / "active.json"
    elif args.activate_demo:
        if set(data.source)!={"synthetic"}:
            raise SystemExit("演示激活仅允许明确标注为 synthetic 的数据")
        target = out / "demo.json"
    if target is not None:
        pending = out / f"{version}.pending"
        pending.write_text(encoded,encoding="utf-8")
        pending.replace(target)
        print(f"Activated manifest: {target}")


if __name__ == "__main__":
    main()
