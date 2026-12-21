THRESHOLDS = {
    "mape_max": .15,
    "picp_min": .80,
    "relative_width_max": .90,
    "real_train_min": 50,
    "real_test_min": 20,
    "annotation_agreement_min": .80,
}


def rejection_reasons(real_train, real_test, annotation):
    reasons = []
    if real_train < THRESHOLDS["real_train_min"] or real_test["count"] < THRESHOLDS["real_test_min"]:
        reasons.append("insufficient_real_samples")
    if annotation.get("agreement", -1) < THRESHOLDS["annotation_agreement_min"]:
        reasons.append("condition_annotation_unverified")
    if real_test["count"] and (
            real_test.get("mape") is None or real_test["mape"] > THRESHOLDS["mape_max"] or real_test["picp"] < THRESHOLDS["picp_min"]
            or real_test["avg_relative_width"] > THRESHOLDS["relative_width_max"]):
        reasons.append("metrics_outside_gate")
    return reasons
