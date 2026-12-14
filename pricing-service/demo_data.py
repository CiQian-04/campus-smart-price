"""Generate synthetic pricing data for a local LightGBM demonstration."""
import argparse
import csv
import random
from datetime import date, timedelta
from math import exp
from pathlib import Path

from app.features import CONDITION, DECAY


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--out", type=Path, default=Path("data/demo-deals.csv"))
    args = parser.parse_args()
    args.out.parent.mkdir(parents=True, exist_ok=True)
    rng = random.Random(42)
    fields = ["published_at", "sample_source", "category_id", "condition_lvl", "original_price", "used_months", "deal_price"]
    with args.out.open("w", newline="", encoding="utf-8") as output:
        writer = csv.DictWriter(output, fieldnames=fields)
        writer.writeheader()
        for index in range(720):
            category = rng.randint(1, 5)
            condition = rng.randint(1, 5)
            price = rng.randint(40, 5000)
            months = rng.randint(0, 24)
            deal = price * CONDITION[condition-1] * exp(-DECAY[category] * months / 12) * rng.uniform(.8, 1.2)
            writer.writerow(dict(published_at=date(2025, 1, 1)+timedelta(days=index//2), sample_source="synthetic",
                                 category_id=category, condition_lvl=condition, original_price=price,
                                 used_months=months, deal_price=round(deal, 2)))


if __name__ == "__main__":
    main()
