import argparse
import json
from datetime import datetime, timezone
from pathlib import Path

import lightgbm as lgb
import numpy as np
import pandas as pd

from app.features import FEATURES, QuoteInput, features, monotonic

WEIGHTS = {"real": 1., "survey": .8, "synthetic": .4, "真实成交": 1., "问卷": .8, "模拟": .4}


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--data", default="data/deals.csv")
    parser.add_argument("--out", default="models")
    args = parser.parse_args()
    data = pd.read_csv(args.data)
    data["published_at"] = pd.to_datetime(data["published_at"], errors="raise", utc=True)
    data = data.sort_values("published_at", kind="stable")
    numeric_prices = pd.to_numeric(data["deal_price"], errors="coerce")
    if not (np.isfinite(numeric_prices) & (numeric_prices > 0)).all():
        raise ValueError("deal_price 必须是正数")
    dates = data.published_at.drop_duplicates().tolist()
    if len(dates) < 3 or len(data) < 10:
        raise ValueError("至少需要 10 条样本和 3 个不同发布时间")
    cutoff = dates[0] + pd.DateOffset(months=8)
    holdout = [d for d in dates if d >= cutoff]
    if len(holdout) < 2:
        holdout = dates[min(len(dates) - 2, max(1, int(len(dates)*2/3))):]
    validation_date, test_date = holdout[0], holdout[len(holdout)//2]
    train = data.published_at < validation_date
    validation = (data.published_at >= validation_date) & (data.published_at < test_date)
    test = data.published_at >= test_date

    rows = []
    for record in data.to_dict("records"):
        raw = {key: value for key, value in record.items() if key in QuoteInput.model_fields and not pd.isna(value)}
        raw.setdefault("publish_month", record["published_at"].month)
        rows.append(features(QuoteInput.model_validate(raw)))
    x = pd.DataFrame(rows, columns=FEATURES)
    y = np.log1p(data.deal_price.to_numpy(dtype=float))
    weights = data.get("sample_source", pd.Series("real", index=data.index)).map(WEIGHTS)
    if weights.isna().any():
        raise ValueError("sample_source 必须是 real、survey 或 synthetic")
    models = {}
    for name, alpha in [("point", None), ("p10", .1), ("p50", .5), ("p90", .9)]:
        objective = {"objective": "regression"} if alpha is None else {"objective": "quantile", "alpha": alpha}
        model = lgb.LGBMRegressor(**objective, n_estimators=800, learning_rate=.05, num_leaves=31, max_depth=6,
                                  min_child_samples=20, colsample_bytree=.8, subsample=.8, subsample_freq=5,
                                  reg_lambda=1., verbosity=-1, n_jobs=2)
        model.fit(x.loc[train.to_numpy()], y[train], sample_weight=weights[train],
                  eval_set=[(x.loc[validation.to_numpy()], y[validation])], eval_sample_weight=[weights[validation]],
                  callbacks=[lgb.early_stopping(50, verbose=False)])
        models[name] = model
    preds = {name: np.expm1(model.predict(x.loc[test.to_numpy()])) for name, model in models.items()}
    low, mid, high = np.asarray([monotonic(a,b,c) for a,b,c in zip(preds["p10"], (preds["point"]+preds["p50"])/2, preds["p90"])]).T
    actual = np.expm1(y[test])
    metrics = {"mae": float(np.mean(abs(actual-mid))), "rmse": float(np.sqrt(np.mean((actual-mid)**2))),
               "mape": float(np.mean(abs(actual-mid)/actual)), "picp": float(np.mean((actual>=low)&(actual<=high))),
               "avg_width": float(np.mean(high-low))}
    out = Path(args.out)
    out.mkdir(parents=True, exist_ok=True)
    now = datetime.now(timezone.utc)
    version = now.strftime("v%Y%m%d-%H%M%S-%f")
    for name, model in models.items():
        (out / f"{version}-{name}.txt").write_text(model.booster_.model_to_string(), encoding="utf-8")
    manifest = {"version": version, "trained_at": now.isoformat(), "features": FEATURES, "sample_size": int(train.sum()),
                "validation_start": str(validation_date), "test_start": str(test_date), "metrics": metrics}
    temporary = out / f"{version}.json"
    temporary.write_text(json.dumps(manifest, indent=2), encoding="utf-8")
    temporary.replace(out / "active.json")
    print(json.dumps(manifest, indent=2))


if __name__ == "__main__":
    main()
