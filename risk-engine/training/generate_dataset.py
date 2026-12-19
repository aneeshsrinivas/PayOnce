"""Reproducible synthetic transaction dataset generator for PayOnce Risk Engine."""
import argparse
import json
from datetime import datetime, timedelta, timezone
from pathlib import Path
import numpy as np
import pandas as pd

FEATURE_COLUMNS = [
    "amount_paise",
    "recent_attempt_count_5m",
    "recent_failed_attempt_count_1h",
    "recent_failure_ratio",
    "amount_to_average_ratio",
    "seconds_since_previous_attempt",
    "history_available",
]


def generate_synthetic_dataset(
    n_samples: int = 25000,
    seed: int = 42,
    suspicious_rate: float = 0.055,
) -> pd.DataFrame:
    rng = np.random.default_rng(seed)
    start_ts = datetime(2026, 1, 1, tzinfo=timezone.utc)
    timestamps = [start_ts + timedelta(seconds=int(i * 18 + rng.integers(0, 10))) for i in range(n_samples)]

    labels = (rng.random(n_samples) < suspicious_rate).astype(int)
    archetypes = np.where(labels == 1, "suspicious_unassigned", "legitimate_normal")

    amount_paise = np.zeros(n_samples, dtype=np.int64)
    recent_attempt_count_5m = np.zeros(n_samples, dtype=np.int64)
    recent_failed_attempt_count_1h = np.zeros(n_samples, dtype=np.int64)
    recent_failure_ratio = np.zeros(n_samples, dtype=np.float64)
    amount_to_average_ratio = np.zeros(n_samples, dtype=np.float64)
    seconds_since_previous_attempt = np.zeros(n_samples, dtype=np.float64)
    history_available = np.ones(n_samples, dtype=bool)

    for i in range(n_samples):
        if labels[i] == 0:
            arch = rng.choice(
                ["normal", "high_value_legit", "burst_legit", "new_merchant", "tech_failure_legit"],
                p=[0.70, 0.08, 0.08, 0.08, 0.06],
            )
            archetypes[i] = f"legitimate_{arch}"
            if arch == "normal":
                amount_paise[i] = int(np.clip(rng.lognormal(9.3, 0.6), 2000, 200000))
                recent_attempt_count_5m[i] = int(rng.poisson(0.7))
                recent_failed_attempt_count_1h[i] = int(rng.poisson(0.2))
                recent_failure_ratio[i] = float(np.clip(rng.beta(1.2, 8.0), 0.0, 0.5))
                amount_to_average_ratio[i] = float(np.clip(rng.lognormal(0.0, 0.35), 0.2, 2.5))
                seconds_since_previous_attempt[i] = float(np.clip(rng.exponential(600), 5.0, 86400.0))
            elif arch == "high_value_legit":
                amount_paise[i] = int(np.clip(rng.lognormal(11.2, 0.4), 50000, 200000))
                recent_attempt_count_5m[i] = int(rng.poisson(0.5))
                recent_failed_attempt_count_1h[i] = 0
                recent_failure_ratio[i] = 0.0
                amount_to_average_ratio[i] = float(np.clip(rng.uniform(2.0, 4.2), 1.5, 4.5))
                seconds_since_previous_attempt[i] = float(np.clip(rng.exponential(1800), 30.0, 86400.0))
            elif arch == "burst_legit":
                amount_paise[i] = int(np.clip(rng.lognormal(9.0, 0.5), 2000, 150000))
                recent_attempt_count_5m[i] = int(rng.integers(3, 7))
                recent_failed_attempt_count_1h[i] = int(rng.poisson(0.4))
                recent_failure_ratio[i] = float(np.clip(rng.beta(1.0, 6.0), 0.0, 0.35))
                amount_to_average_ratio[i] = float(np.clip(rng.lognormal(0.0, 0.25), 0.4, 1.8))
                seconds_since_previous_attempt[i] = float(np.clip(rng.exponential(45), 1.0, 300.0))
            elif arch == "new_merchant":
                history_available[i] = False
                amount_paise[i] = int(np.clip(rng.lognormal(9.4, 0.7), 2000, 180000))
                recent_attempt_count_5m[i] = 0
                recent_failed_attempt_count_1h[i] = 0
                recent_failure_ratio[i] = 0.0
                amount_to_average_ratio[i] = 1.0
                seconds_since_previous_attempt[i] = 86400.0
            else:  # tech_failure_legit
                amount_paise[i] = int(np.clip(rng.lognormal(9.2, 0.5), 2000, 150000))
                recent_attempt_count_5m[i] = int(rng.integers(1, 4))
                recent_failed_attempt_count_1h[i] = int(rng.integers(1, 3))
                recent_failure_ratio[i] = float(np.clip(rng.uniform(0.3, 0.65), 0.0, 1.0))
                amount_to_average_ratio[i] = float(np.clip(rng.lognormal(0.0, 0.25), 0.5, 1.6))
                seconds_since_previous_attempt[i] = float(np.clip(rng.exponential(120), 5.0, 3600.0))
        else:
            arch = rng.choice(
                ["velocity", "repeated_failure", "amount_anomaly", "combined", "abrupt_change"],
                p=[0.22, 0.22, 0.20, 0.22, 0.14],
            )
            archetypes[i] = f"suspicious_{arch}"
            if arch == "velocity":
                amount_paise[i] = int(np.clip(rng.lognormal(9.8, 0.6), 5000, 200000))
                recent_attempt_count_5m[i] = int(rng.integers(5, 14))
                recent_failed_attempt_count_1h[i] = int(rng.integers(1, 5))
                recent_failure_ratio[i] = float(np.clip(rng.uniform(0.25, 0.75), 0.0, 1.0))
                amount_to_average_ratio[i] = float(np.clip(rng.uniform(1.2, 3.0), 0.8, 4.0))
                seconds_since_previous_attempt[i] = float(np.clip(rng.exponential(15), 1.0, 90.0))
            elif arch == "repeated_failure":
                amount_paise[i] = int(np.clip(rng.lognormal(9.6, 0.6), 5000, 200000))
                recent_attempt_count_5m[i] = int(rng.integers(3, 8))
                recent_failed_attempt_count_1h[i] = int(rng.integers(3, 10))
                recent_failure_ratio[i] = float(np.clip(rng.uniform(0.6, 1.0), 0.5, 1.0))
                amount_to_average_ratio[i] = float(np.clip(rng.uniform(1.0, 2.8), 0.5, 3.5))
                seconds_since_previous_attempt[i] = float(np.clip(rng.exponential(35), 1.0, 240.0))
            elif arch == "amount_anomaly":
                amount_paise[i] = int(np.clip(rng.lognormal(11.5, 0.4), 80000, 200000))
                recent_attempt_count_5m[i] = int(rng.integers(2, 6))
                recent_failed_attempt_count_1h[i] = int(rng.integers(1, 4))
                recent_failure_ratio[i] = float(np.clip(rng.uniform(0.3, 0.8), 0.0, 1.0))
                amount_to_average_ratio[i] = float(np.clip(rng.uniform(3.2, 8.0), 2.5, 10.0))
                seconds_since_previous_attempt[i] = float(np.clip(rng.exponential(90), 2.0, 600.0))
            elif arch == "combined":
                amount_paise[i] = int(np.clip(rng.lognormal(10.8, 0.5), 30000, 200000))
                recent_attempt_count_5m[i] = int(rng.integers(4, 10))
                recent_failed_attempt_count_1h[i] = int(rng.integers(2, 7))
                recent_failure_ratio[i] = float(np.clip(rng.uniform(0.5, 0.95), 0.3, 1.0))
                amount_to_average_ratio[i] = float(np.clip(rng.uniform(2.5, 6.0), 1.8, 8.0))
                seconds_since_previous_attempt[i] = float(np.clip(rng.exponential(25), 1.0, 180.0))
            else:  # abrupt_change
                amount_paise[i] = int(np.clip(rng.lognormal(10.6, 0.6), 20000, 200000))
                recent_attempt_count_5m[i] = int(rng.integers(3, 8))
                recent_failed_attempt_count_1h[i] = int(rng.integers(2, 5))
                recent_failure_ratio[i] = float(np.clip(rng.uniform(0.4, 0.85), 0.2, 1.0))
                amount_to_average_ratio[i] = float(np.clip(rng.uniform(2.2, 5.0), 1.5, 6.0))
                seconds_since_previous_attempt[i] = float(np.clip(rng.exponential(40), 1.0, 300.0))

    return pd.DataFrame({
        "event_timestamp": [t.isoformat() for t in timestamps],
        "merchant_id": [f"m-{int(rng.integers(1, 51)):03d}" for _ in range(n_samples)],
        "amount_paise": amount_paise,
        "recent_attempt_count_5m": recent_attempt_count_5m,
        "recent_failed_attempt_count_1h": recent_failed_attempt_count_1h,
        "recent_failure_ratio": np.round(recent_failure_ratio, 4),
        "amount_to_average_ratio": np.round(amount_to_average_ratio, 4),
        "seconds_since_previous_attempt": np.round(seconds_since_previous_attempt, 2),
        "history_available": history_available,
        "archetype": archetypes,
        "is_suspicious": labels,
    })


def main() -> None:
    parser = argparse.ArgumentParser()
    parser.add_argument("--n-samples", type=int, default=25000)
    parser.add_argument("--seed", type=int, default=42)
    parser.add_argument("--suspicious-rate", type=float, default=0.055)
    parser.add_argument("--out-dir", type=str, default=str(Path(__file__).resolve().parent / "data"))
    args = parser.parse_args()

    out_dir = Path(args.out_dir)
    out_dir.mkdir(parents=True, exist_ok=True)
    df = generate_synthetic_dataset(args.n_samples, args.seed, args.suspicious_rate)
    csv_path = out_dir / "synthetic_transactions.csv"
    df.to_csv(csv_path, index=False)

    summary = {
        "seed": args.seed,
        "totalObservations": int(len(df)),
        "legitimateObservations": int((df["is_suspicious"] == 0).sum()),
        "suspiciousObservations": int((df["is_suspicious"] == 1).sum()),
        "suspiciousRate": round(float(df["is_suspicious"].mean()), 4),
        "archetypeCounts": {str(k): int(v) for k, v in df["archetype"].value_counts().to_dict().items()},
    }
    artifacts_dir = Path(__file__).resolve().parent.parent / "artifacts"
    artifacts_dir.mkdir(parents=True, exist_ok=True)
    with open(artifacts_dir / "dataset_summary.json", "w", encoding="utf-8") as f:
        json.dump(summary, f, indent=2)
    print(f"Generated {len(df)} rows -> {csv_path}")


if __name__ == "__main__":
    main()
