import math
from collections import Counter
from datetime import datetime
from decimal import Decimal, ROUND_DOWN
from typing import Literal
from zoneinfo import ZoneInfo

from pydantic import BaseModel, ConfigDict, Field

CONDITION = (.85, .72, .58, .42, .30)
DECAY = {1: .55, 2: .70, 3: .60, 4: .50, 5: .40}
LIFETIME = {1: 24, 2: 48, 3: 36, 4: 48, 5: 72}
SEASON = {1: 1.05, 2: 1., 3: .98, 4: .92}
WEAR = ("划痕", "磨损", "破损", "裂", "缺", "掉漆", "scratched", "wear", "broken")
BRANDS = ("apple", "sony", "dell", "联想", "苹果", "华为", "小米", "三星")
FEATURE_VERSION = "campus-price-v2"
PRICING_POLICY = "condition-age-original-cap-v4"


class Candidate(BaseModel):
    model_config = ConfigDict(allow_inf_nan=False)
    item_id: int = Field(gt=0)
    title: str = Field(max_length=80)
    description: str | None = None
    price: float = Field(gt=0)
    condition_lvl: int = Field(ge=1, le=5)
    used_months: int | None = Field(default=None, ge=0, le=240)
    status: Literal[1, 3]


class QuoteInput(BaseModel):
    model_config = ConfigDict(extra="forbid", allow_inf_nan=False)
    parent_category_id: int | None = Field(default=None, gt=0)
    feature_version: Literal["campus-price-v2"] = FEATURE_VERSION
    category_id: int = Field(gt=0)
    original_price: float | None = Field(default=None, ge=.01, le=99_999_999.99)
    condition_lvl: int = Field(ge=1, le=5)
    used_months: int = Field(default=0, ge=0, le=240)
    accessories: int = Field(default=2, ge=0, le=2)
    in_warranty: bool = False
    publish_month: int = Field(default_factory=lambda: datetime.now(ZoneInfo("Asia/Shanghai")).month, ge=1, le=12)
    brand: str = Field(default="", max_length=32)
    title: str = Field(default="", max_length=80)
    description: str = Field(default="", max_length=5000)
    campus: str = Field(default="", max_length=32)
    has_photo: bool = False
    img_wear_score: float | None = Field(default=None, ge=0, le=1)
    category_median: float | None = Field(default=None, gt=0)
    category_median_used_months: float = Field(default=0, ge=0, le=240)
    cat_p25_price: float = Field(default=0, ge=0)
    cat_p75_price: float = Field(default=0, ge=0)
    cat_onsale_cnt: int = Field(default=0, ge=0)
    cat_deal_cnt_30d: int = Field(default=0, ge=0)
    candidates: list[Candidate] = Field(default_factory=list, max_length=60)


def phase(month):
    if month in (2, 3, 9, 10):
        return 1
    if month in (1, 6, 12):
        return 3
    if month in (5, 7):
        return 4
    return 2


def usage_factor(category, months):
    return math.exp(-DECAY.get(category, .55) * months / 12)


def baseline(r):
    anchor = r.original_price if r.original_price is not None else r.category_median
    if anchor is None:
        raise ValueError("缺少原价和品类成交中位数")
    reference_months = 0 if r.original_price is not None else r.category_median_used_months
    decay = usage_factor(r.category_id, r.used_months - reference_months)
    return max(.01, anchor * decay * CONDITION[r.condition_lvl - 1] * SEASON[phase(r.publish_month)])


def features(r):
    original = r.original_price or r.category_median or 0
    description = r.description.lower()
    wear = sum(description.count(word) for word in WEAR)
    return {
        "category_id": r.category_id, "brand_tier": 3 if not r.brand else 1 if r.brand.lower() in BRANDS else 2,
        "original_price": original, "original_price_missing": int(r.original_price is None),
        "used_months": r.used_months, "used_ratio": r.used_months / LIFETIME.get(r.category_id, 36),
        "accessories": r.accessories, "in_warranty": int(r.in_warranty),
        "condition_score": CONDITION[r.condition_lvl - 1], "desc_wear_score": min(1, wear / 5),
        "desc_len": math.log1p(len(description)), "has_photo": int(r.has_photo),
        "img_wear_score": r.img_wear_score if r.img_wear_score is not None else float("nan"),
        "cat_p25_price": r.cat_p25_price, "cat_p75_price": r.cat_p75_price,
        "cat_onsale_cnt": math.log1p(r.cat_onsale_cnt), "cat_deal_cnt_30d": r.cat_deal_cnt_30d,
        "supply_demand_ratio": r.cat_onsale_cnt / (1 + r.cat_deal_cnt_30d),
        "semester_phase": phase(r.publish_month), "publish_month": r.publish_month,
        "title_len": math.log1p(len(r.title)), "desc_digit_ratio": sum(c.isdigit() for c in description) / max(1, len(description)),
        "desc_wear_terms": len([word for word in WEAR if word in description]),
        "market_spread": max(0, r.cat_p75_price-r.cat_p25_price),
        "market_median_ratio": original / r.category_median if r.category_median else 0,
        "photo_wear_missing": int(r.img_wear_score is None),
    }


FEATURES = tuple(features(QuoteInput(category_id=1, condition_lvl=1)))


def monotonic(p10, p50, p90):
    if not all(math.isfinite(value) for value in (p10, p50, p90)):
        raise ValueError("预测价格必须为有限值")
    low, mid, high = sorted(max(.01, x) for x in (p10, p50, p90))
    return max(low, .4 * mid), mid, min(high, 2 * mid)


def calibrated_interval(p10, p50, p90, log_margin=0.0):
    low, mid, high = monotonic(p10, p50, p90)
    low = math.expm1(math.log1p(low) - log_margin)
    high = math.expm1(math.log1p(high) + log_margin)
    return max(.01, low, .4 * mid), mid, min(high, 2 * mid)


def cap_at_original_price(prices, original_price, age_factor=1.0):
    if original_price is None:
        return tuple(prices)
    original = Decimal(str(original_price))
    limit = original * Decimal(str(age_factor))
    ceiling = max(.01, float(limit.quantize(Decimal(".01"), rounding=ROUND_DOWN)))
    return tuple(min(float(price), ceiling) for price in prices)


def model_intervals(models, comparisons, usage_factors, log_margin=0.0):
    import numpy as np
    from sklearn.isotonic import isotonic_regression

    prices = {name: np.expm1(model.predict(comparisons, num_threads=1)) for name, model in models.items()}
    midpoint = (prices["point"] + prices["p50"]) / 2
    groups = np.column_stack((prices["p10"], midpoint, prices["p90"])).reshape(-1, len(CONDITION), 3)
    groups *= np.asarray(usage_factors)[:, None, None]
    intervals = np.array([[calibrated_interval(*row, log_margin) for row in group] for group in groups])
    for group in intervals:
        for column in range(group.shape[1]):
            values = group[:, column]
            if np.any(values[1:] > values[:-1]):
                group[:, column] = isotonic_regression(values, increasing=False)
    return intervals


def grams(text):
    clean = "".join(c for c in text.lower() if c.isalnum())
    return Counter(clean[i:i+2] for i in range(max(0, len(clean)-1)))


def comparable_price(row, category):
    return row["price"] * (CONDITION[0] / CONDITION[row["conditionLevel"] - 1]) / usage_factor(category, row["usedMonths"] or 0)


def similar(r, reference):
    text = grams(r.title + r.description)
    text_norm = sum(v*v for v in text.values())
    ranked = []
    for row in r.candidates:
        match = {"itemId": row.item_id, "title": row.title, "price": row.price,
                 "conditionLevel": row.condition_lvl, "usedMonths": row.used_months, "status": row.status}
        relative_price = comparable_price(match, r.category_id) / reference
        if not 1/3 <= relative_price <= 3:
            continue
        other = grams(row.title + (row.description or ""))
        numerator = sum(amount * other.get(term, 0) for term, amount in text.items())
        denominator = math.sqrt(text_norm * sum(v*v for v in other.values()))
        cosine = numerator/denominator if denominator else 0
        price_score = math.exp(-abs(math.log(relative_price)))
        score = .5 * (price_score + cosine) if text_norm else price_score
        if score >= .35:
            ranked.append({**match, "similarity": round(score, 4)})
    return sorted(ranked, key=lambda row: row["similarity"], reverse=True)[:5]
