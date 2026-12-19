# PayOnce Risk Intelligence — Model Card & Guide

- **Model Version:** `risk-model-v1` (`logistic_regression`, `class_weight="balanced"`, `seed=42`)
- **Feature Schema:** `risk-features-v1` (`amount_paise`, `recent_attempt_count_5m`, `recent_failed_attempt_count_1h`, `recent_failure_ratio`, `amount_to_average_ratio`, `seconds_since_previous_attempt`, `history_available`)
- **Dataset:** 25,000 synthetic transactions (5.5% suspicious prevalence, chronological 70/15/15 train/val/test split).
- **Held-out Test Evaluation:**
  - Rule-based baseline: Precision `0.9944`, Recall `0.9086`, F1 `0.9496`, PR-AUC `0.9687`
  - Logistic Regression (selected): Precision `0.9657`, Recall `1.0`, F1 `0.9825`, PR-AUC `1.0`, ROC-AUC `1.0`
  - Random Forest: Precision `0.985`, Recall `1.0`, F1 `0.9924`, PR-AUC `0.9999`, ROC-AUC `1.0`
- **Limitations:** Trained exclusively on synthetic data; advisory-only; never blocks payments or overrides authoritative financial state.
- **Reproducibility:**
  ```powershell
  cd risk-engine
  python training/generate_dataset.py
  python training/train.py
  python -m unittest -v tests/test_risk_engine.py
  ```
