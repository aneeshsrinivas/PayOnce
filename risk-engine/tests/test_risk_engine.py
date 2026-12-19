"""Automated unit and API tests for PayOnce Risk Engine."""
import sys
import unittest
from pathlib import Path
from fastapi.testclient import TestClient

ROOT = Path(__file__).resolve().parent.parent
if str(ROOT) not in sys.path:
    sys.path.insert(0, str(ROOT))

from app import main as risk_main
from app.rules import evaluate_rules
from app.schemas import FEATURE_SCHEMA_VERSION, RiskFeatures
from training.generate_dataset import FEATURE_COLUMNS, generate_synthetic_dataset


class RiskEngineTests(unittest.TestCase):
    def test_dataset_reproducibility_and_no_leakage_fields(self):
        df1 = generate_synthetic_dataset(n_samples=200, seed=42)
        df2 = generate_synthetic_dataset(n_samples=200, seed=42)
        df3 = generate_synthetic_dataset(n_samples=200, seed=99)
        self.assertTrue(df1.equals(df2))
        self.assertFalse(df1.equals(df3))
        for col in FEATURE_COLUMNS:
            self.assertIn(col, df1.columns)
        for forbidden in ("final_outcome", "webhook_result", "refund_outcome", "reconciliation_finding"):
            self.assertNotIn(forbidden, df1.columns)

    def test_rules_trigger_and_neutral_behaviour(self):
        low = RiskFeatures(
            amountPaise=5000,
            recentAttemptCount5m=0,
            recentFailedAttemptCount1h=0,
            recentFailureRatio=0.0,
            amountToAverageRatio=1.0,
            secondsSincePreviousAttempt=600.0,
            historyAvailable=True,
        )
        s_low, b_low, r_low = evaluate_rules(low)
        self.assertEqual(s_low, 0)
        self.assertEqual(b_low, "LOW")
        self.assertEqual(r_low, [])

        high = RiskFeatures(
            amountPaise=180000,
            recentAttemptCount5m=7,
            recentFailedAttemptCount1h=4,
            recentFailureRatio=0.8,
            amountToAverageRatio=4.0,
            secondsSincePreviousAttempt=10.0,
            historyAvailable=True,
        )
        s_high, b_high, r_high = evaluate_rules(high)
        self.assertGreaterEqual(s_high, 60)
        self.assertEqual(b_high, "HIGH")
        self.assertIn("HIGH_AMOUNT_RELATIVE_TO_HISTORY", r_high)
        self.assertIn("ELEVATED_ATTEMPT_VELOCITY", r_high)

    def test_api_health_model_info_and_scoring(self):
        with TestClient(risk_main.app) as client:
            h = client.get("/health")
            self.assertEqual(h.status_code, 200)
            self.assertTrue(h.json()["modelLoaded"])

            mi = client.get("/model-info")
            self.assertEqual(mi.status_code, 200)
            self.assertEqual(mi.json()["featureSchemaVersion"], FEATURE_SCHEMA_VERSION)

            res = client.post(
                "/v1/risk/score",
                json={
                    "featureSchemaVersion": FEATURE_SCHEMA_VERSION,
                    "features": {
                        "amountPaise": 15000,
                        "recentAttemptCount5m": 1,
                        "recentFailedAttemptCount1h": 0,
                        "recentFailureRatio": 0.0,
                        "amountToAverageRatio": 1.1,
                        "secondsSincePreviousAttempt": 300.0,
                        "historyAvailable": True,
                    },
                },
            )
            self.assertEqual(res.status_code, 200)
            body = res.json()
            self.assertEqual(body["assessmentStatus"], "COMPLETED")
            self.assertIn(body["riskBand"], ("LOW", "MEDIUM", "HIGH"))
            self.assertGreaterEqual(body["riskScore"], 0.0)
            self.assertLessEqual(body["riskScore"], 100.0)

            bad_schema = client.post(
                "/v1/risk/score",
                json={
                    "featureSchemaVersion": "risk-features-v999",
                    "features": {
                        "amountPaise": 15000,
                        "recentAttemptCount5m": 1,
                        "recentFailedAttemptCount1h": 0,
                        "recentFailureRatio": 0.0,
                        "amountToAverageRatio": 1.1,
                        "secondsSincePreviousAttempt": 300.0,
                        "historyAvailable": True,
                    },
                },
            )
            self.assertEqual(bad_schema.status_code, 400)


if __name__ == "__main__":
    unittest.main()
