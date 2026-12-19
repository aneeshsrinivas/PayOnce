"""Deterministic explainable rule-based risk scoring baseline."""
from typing import List, Tuple
from app.schemas import RiskFeatures

RULE_CONFIG_VERSION = "risk-rules-v1"


def evaluate_rules(f: RiskFeatures) -> Tuple[int, str, List[str]]:
    """Return (rule_score 0..100, risk_band, triggered reason_codes)."""
    score = 0
    reasons: List[str] = []

    if f.historyAvailable and f.amountToAverageRatio >= 3.0:
        score += 30
        reasons.append("HIGH_AMOUNT_RELATIVE_TO_HISTORY")
    elif f.historyAvailable and f.amountToAverageRatio >= 2.0:
        score += 15
        reasons.append("ELEVATED_AMOUNT_RELATIVE_TO_HISTORY")

    if f.recentAttemptCount5m >= 5:
        score += 30
        reasons.append("ELEVATED_ATTEMPT_VELOCITY")
    elif f.recentAttemptCount5m >= 3:
        score += 15
        reasons.append("MODERATE_ATTEMPT_VELOCITY")

    if f.recentFailedAttemptCount1h >= 3:
        score += 25
        reasons.append("MULTIPLE_RECENT_FAILURES")

    if f.recentFailureRatio >= 0.6 and f.recentFailedAttemptCount1h >= 2:
        score += 20
        reasons.append("ELEVATED_FAILURE_RATIO")

    if (
        f.historyAvailable
        and f.amountToAverageRatio >= 2.0
        and f.recentAttemptCount5m >= 3
    ):
        score += 15
        reasons.append("COMBINED_ACTIVITY_ANOMALY")

    if not f.historyAvailable and f.amountPaise >= 150000:
        score += 15
        reasons.append("INSUFFICIENT_HISTORY")

    score = min(100, max(0, score))
    if score >= 60:
        band = "HIGH"
    elif score >= 30:
        band = "MEDIUM"
    else:
        band = "LOW"
    return score, band, reasons
