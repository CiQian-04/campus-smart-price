import math
import unittest
from unittest.mock import patch

import numpy as np

from app.features import FEATURES, QuoteInput
from app.main import app, predict


class FakeModel:
    def __init__(self, prices):
        self.prices = prices

    def predict(self, rows, *, num_threads, pred_contrib=False):
        if pred_contrib:
            return np.zeros((len(rows), len(FEATURES) + 1))
        return np.asarray([math.log1p(price) for price in self.prices])


class ConditionPricingTest(unittest.TestCase):
    def test_retention_model_scales_by_original_and_only_handles_supported_inputs(self):
        metadata=dict.fromkeys(("dataset","annotation_quality","splits","per_category_metrics",
                                "quality_gate","feature_version"),{})
        metadata.update(version="retention",target="retention_pct",training_categories={"2":120})
        models={name:FakeModel([86,72,60,41,27]) for name in ("point","p10","p50","p90")}
        with patch.object(app.state,"model",(metadata,models,True),create=True), \
                patch.object(app.state,"load_error",False,create=True):
            quotes=self.quotes(original_price=1000)
            self.assert_ordered(quotes,"model")
            self.assertEqual(quotes[1]["p50"],720)
            self.assertTrue(quotes[1]["demoModel"])
            self.assertLess(self.quotes(original_price=1000,used_months=5)[1]["p50"],720)
            for row in (QuoteInput(category_id=2,category_median=500,condition_lvl=1),
                        QuoteInput(category_id=10,original_price=500,condition_lvl=1)):
                self.assertEqual(predict(row)["source"],"baseline")

    def quotes(self, candidates=(), original_price=1200, used_months=0):
        return [
            predict(QuoteInput(category_id=2, original_price=original_price, condition_lvl=grade, publish_month=12,
                               title="ThinkPad T14", used_months=used_months, candidates=list(candidates)))
            for grade in range(1, 6)
        ]

    def assert_ordered(self, quotes, source):
        bounds = [(row["p10"], row["p50"], row["p90"]) for row in quotes]
        for low, mid, high in bounds:
            self.assertTrue(0 < low <= mid <= high)
        for better, worse in zip(bounds, bounds[1:]):
            self.assertTrue(all(a >= b for a, b in zip(better, worse)), bounds)
        self.assertEqual({row["source"] for row in quotes}, {source})

    def test_similar_prices_are_normalized_to_common_condition(self):
        candidates = [
            {"item_id": i, "title": "ThinkPad T14", "price": 500 if i <= 3 else 1000,
             "condition_lvl": 1 if i <= 3 else 2, "status": 1}
            for i in range(1, 7)
        ]
        with patch.object(app.state, "model", None, create=True), patch.object(app.state, "load_error", False, create=True):
            quotes = self.quotes(candidates)
        self.assert_ordered(quotes, "similar")
        self.assertGreater(quotes[0]["p50"], quotes[1]["p50"])
        self.assertEqual(quotes[0]["similar_items"], quotes[1]["similar_items"])
        self.assertEqual({item["price"] for item in quotes[0]["similar_items"]}, {500, 1000})

    def test_similar_estimate_respects_original_price_after_condition_adjustment(self):
        inputs = QuoteInput(category_id=1, original_price=100, condition_lvl=1, used_months=3,
                            publish_month=12, candidates=[
                                {"item_id": i, "title": "Textbook", "price": price, "condition_lvl": 3, "used_months": 3, "status": 1}
                                for i, price in enumerate((48, 48, 70, 70, 70), start=1)
                            ])
        with patch.object(app.state, "model", None, create=True), patch.object(app.state, "load_error", False, create=True):
            quote = predict(inputs)
        self.assertEqual((quote["source"], quote["p10"], quote["p50"], quote["p90"]), ("similar", 70.34, 100, 100))
        self.assertTrue(quote["originalPriceCapApplied"])

    def test_one_additional_month_reduces_similar_quote_with_the_same_matches(self):
        textbook = QuoteInput(category_id=1, original_price=100, condition_lvl=2, used_months=8, publish_month=12,
                              candidates=[
                                  {"item_id": i, "title": "Textbook", "price": price, "condition_lvl": 3,
                                   "used_months": age, "status": 3}
                                  for i, (price, age) in enumerate(((48, 6), (48, 6), (70, 5), (70, 5), (70, 5)), start=1)
                              ])
        with patch.object(app.state, "model", None, create=True), patch.object(app.state, "load_error", False, create=True):
            eight = predict(textbook)
            nine = predict(textbook.model_copy(update={"used_months": 9}))
        self.assert_ordered([eight, nine], "similar")
        self.assertEqual(eight["similar_items"], nine["similar_items"])
        for field in ("p10", "p50", "p90"):
            self.assertGreater(eight[field], nine[field])

    def test_baseline_prices_still_decrease(self):
        with patch.object(app.state, "model", None, create=True), patch.object(app.state, "load_error", False, create=True):
            quotes = self.quotes()
        self.assert_ordered(quotes, "baseline")
        self.assertGreater(quotes[0]["p50"], quotes[1]["p50"])

    def test_baseline_caps_at_original_instead_of_rounding_above_it(self):
        original = QuoteInput(category_id=1, original_price=100.005, condition_lvl=1, publish_month=12)
        market = QuoteInput(category_id=1, category_median=100, condition_lvl=1, publish_month=12)
        with patch.object(app.state, "model", None, create=True), patch.object(app.state, "load_error", False, create=True):
            capped = predict(original)
            uncapped = predict(market)
        self.assertEqual(capped["p90"], 100)
        self.assertTrue(capped["originalPriceCapApplied"])
        self.assertGreater(uncapped["p90"], 100)
        self.assertNotIn("originalPriceCapApplied", uncapped)

    def test_missing_original_uses_age_of_category_transactions_as_baseline_reference(self):
        market = QuoteInput(category_id=1, category_median=100, category_median_used_months=8,
                            condition_lvl=2, used_months=8, publish_month=12)
        with patch.object(app.state, "model", None, create=True), patch.object(app.state, "load_error", False, create=True):
            eight = predict(market)
            nine = predict(market.model_copy(update={"used_months": 9}))
        self.assertEqual(eight["pricingContext"]["usageAdjustment"], 0)
        self.assertGreater(eight["p50"], nine["p50"])

    def test_model_corrects_crossed_quantiles_and_inverted_condition_prices(self):
        metadata = dict.fromkeys(("dataset", "annotation_quality", "splits", "per_category_metrics", "quality_gate",
                                  "feature_version"), {})
        metadata.update(version="test", training_categories={"2":120}, calibration={"log_margin": .1})
        models = {
            "point": FakeModel([300, 600, 450, 350, 200]),
            "p10": FakeModel([280, 650, 420, 300, 150]),
            "p50": FakeModel([310, 650, 420, 300, 150]),
            "p90": FakeModel([340, 590, 490, 380, 220]),
        }
        with patch.object(app.state, "model", (metadata, models, True), create=True), \
                patch.object(app.state, "load_error", False, create=True):
            quotes = self.quotes()
            capped = self.quotes(original_price=300)
            older = self.quotes(used_months=9)
            capped_older = self.quotes(original_price=300, used_months=9)
        self.assert_ordered(quotes, "model")
        self.assertEqual(quotes[0]["p50"], quotes[1]["p50"])
        self.assertGreater(quotes[1]["p50"], quotes[-1]["p50"])
        self.assert_ordered(capped, "model")
        self.assertEqual(capped[0]["p90"], 300)
        self.assertTrue(capped[0]["originalPriceCapApplied"])
        self.assertTrue(capped_older[0]["originalPriceCapApplied"])
        self.assertGreater(capped[0]["p50"], capped_older[0]["p50"])
        for recent, aged in zip(quotes, older):
            for field in ("p10", "p50", "p90"):
                self.assertGreater(recent[field], aged[field])
