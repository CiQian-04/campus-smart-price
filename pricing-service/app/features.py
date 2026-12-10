import math
from collections import Counter
from datetime import date

from pydantic import BaseModel, Field

CONDITION = (.85, .72, .58, .42, .30)
DECAY = {1: .55, 2: .70, 3: .60, 4: .50, 5: .40}
LIFETIME = {1: 24, 2: 48, 3: 36, 4: 48, 5: 72}
SEASON = {1: 1.05, 2: 1., 3: .98, 4: .92}
WEAR = ("划痕", "磨损", "破损", "裂", "缺", "掉漆", "scratched", "wear", "broken")
BRANDS = ("apple", "sony", "dell", "联想", "苹果", "华为", "小米", "三星")


class QuoteInput(BaseModel):
    category_id: int = Field(gt=0)
    original_price: float | None = Field(default=None, ge=.01, le=99_999_999.99)
    condition_lvl: int = Field(ge=1, le=5)
    used_months: int = Field(default=0, ge=0, le=240)
    accessories: int = Field(default=2, ge=0, le=2)
    in_warranty: bool = False
    publish_month: int = Field(default_factory=lambda: date.today().month, ge=1, le=12)
    brand: str = ""
    title: str = ""
    description: str = ""
    campus: str = ""
    has_photo: bool = False
    img_wear_score: float | None = Field(default=None, ge=0, le=1)
    category_median: float | None = Field(default=None, gt=0)
    cat_p25_price: float = Field(default=0, ge=0)
    cat_p75_price: float = Field(default=0, ge=0)
    cat_onsale_cnt: int = Field(default=0, ge=0)
    cat_deal_cnt_30d: int = Field(default=0, ge=0)
    candidates: list[dict] = Field(default_factory=list)


def phase(month):
    if month in (2, 3, 9, 10):
        return 1
    if month in (1, 6, 12):
        return 3
    if month in (5, 7):
        return 4
    return 2


def baseline(r):
    anchor = r.original_price if r.original_price is not None else r.category_median
    if anchor is None:
        raise ValueError("缺少原价和品类成交中位数")
    decay = math.exp(-DECAY.get(r.category_id, .55) * r.used_months / 12) if r.original_price is not None else 1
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
    low, mid, high = sorted(max(.01, x) for x in (p10, p50, p90))
    return max(low, .4 * mid), mid, min(high, 2 * mid)


def grams(text):
    clean = "".join(c for c in text.lower() if c.isalnum())
    return Counter(clean[i:i+2] for i in range(max(0, len(clean)-1)))


def similar(r, expected):
    text = grams(r.title + r.description)
    ranked = []
    for row in r.candidates[:60]:
        price = float(row["price"])
        gap = abs(int(row["condition_lvl"]) - r.condition_lvl)
        if not expected/3 <= price <= expected*3 or gap > 2:
            continue
        other = grams(row["title"] + (row.get("description") or ""))
        numerator = sum(amount * other.get(term, 0) for term, amount in text.items())
        denominator = math.sqrt(sum(v*v for v in text.values()) * sum(v*v for v in other.values()))
        cosine = numerator/denominator if denominator else 0
        score = .50*(1-gap/3) + .25*math.exp(-abs(math.log(price/expected))) + .25*cosine
        if score >= .35:
            ranked.append({
                "itemId": row["item_id"], "title": row["title"], "price": price, "conditionLevel": row["condition_lvl"],
                "status": row["status"], "similarity": round(score, 4),
            })
    return sorted(ranked, key=lambda row: row["similarity"], reverse=True)[:5]
