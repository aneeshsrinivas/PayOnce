"""Train, evaluate, and export PayOnce Risk Intelligence model."""
import hashlib
import json
import sys
import time
from pathlib import Path
from typing import Any, Dict, Tuple
import joblib
import numpy as np
import pandas as pd
from sklearn.ensemble import RandomForestClassifier
from sklearn.impute import SimpleImputer
from sklearn.linear_model import LogisticRegression
from sklearn.metrics import (
    average_precision_score,
    confusion_matrix,
    f1_score,
    precision_score,
    recall_score,
    roc_auc_score,
)
from sklearn.pipeline import Pipeline
from sklearn.preprocessing import StandardScaler

ROOT = Path(__file__).resolve().parent.parent
if str(ROOT) not in sys.path:
    sys.path.insert(0, str(ROOT))

from app.rules import evaluate_rules
from app.schemas import FEATURE_SCHEMA_VERSION, RiskFeatures
from training.generate_dataset import FEATURE_COLUMNS, generate_synthetic_dataset


def _eval_predictions(y_true: np.ndarray, y_prob: np.ndarray, threshold: float) -> Dict[str, Any]:
    y_pred = (y_prob >= threshold).astype(int)
    tn, fp, fn, tp = confusion_matrix(y_true, y_pred, labels=[0, 1]).ravel()
    return {
        "threshold": round(float(threshold), 4),
        "precision": round(float(precision_score(y_true, y_pred, zero_division=0)), 4),
        "recall": round(float(recall_score(y_true, y_pred, zero_division=0)), 4),
        "f1": round(float(f1_score(y_true, y_pred, zero_division=0)), 4),
        "prAuc": round(float(average_precision_score(y_true, y_prob)), 4),
        "rocAuc": round(float(roc_auc_score(y_true, y_prob)), 4),
        "confusionMatrix": {"tn": int(tn), "fp": int(fp), "fn": int(fn), "tp": int(tp)},
    }


def _select_best_threshold(y_val: np.ndarray, y_prob: np.ndarray) -> float:
    best_t, best_f1 = 0.5, -1.0
    for t in np.linspace(0.2, 0.85, 27):
        f1 = f1_score(y_val, (y_prob >= t).astype(int), zero_division=0)
        if f1 > best_f1:
            best_f1 = f1
            best_t = float(t)
    return best_t


def _rule_scores(df: pd.DataFrame) -> np.ndarray:
    scores = []
    for row in df.itertuples(index=False):
        rf = RiskFeatures(
            amountPaise=int(row.amount_paise),
            recentAttemptCount5m=int(row.recent_attempt_count_5m),
            recentFailedAttemptCount1h=int(row.recent_failed_attempt_count_1h),
            recentFailureRatio=float(row.recent_failure_ratio),
            amountToAverageRatio=float(row.amount_to_average_ratio),
            secondsSincePreviousAttempt=float(row.seconds_since_previous_attempt),
            historyAvailable=bool(row.history_available),
        )
        s, _, _ = evaluate_rules(rf)
        scores.append(s / 100.0)
    return np.array(scores, dtype=np.float64)


def train_and_evaluate(seed: int = 42) -> Dict[str, Any]:
    data_path = ROOT / "training" / "data" / "synthetic_transactions.csv"
    if data_path.exists():
        df = pd.read_csv(data_path)
    else:
        df = generate_synthetic_dataset(25000, seed, 0.055)

    n = len(df)
    n_train = int(n * 0.70)
    n_val = int(n * 0.85)
    df_train, df_val, df_test = df.iloc[:n_train], df.iloc[n_train:n_val], df.iloc[n_val:]

    X_train = df_train[FEATURE_COLUMNS].astype(float).to_numpy()
    y_train = df_train["is_suspicious"].to_numpy()
    X_val = df_val[FEATURE_COLUMNS].astype(float).to_numpy()
    y_val = df_val["is_suspicious"].to_numpy()
    X_test = df_test[FEATURE_COLUMNS].astype(float).to_numpy()
    y_test = df_test["is_suspicious"].to_numpy()

    # 1. Rule-based baseline
    rule_val_prob = _rule_scores(df_val)
    rule_test_prob = _rule_scores(df_test)
    rule_eval = _eval_predictions(y_test, rule_test_prob, 0.60)

    # 2. Logistic Regression
    t0 = time.perf_counter()
    lr_pipe = Pipeline([
        ("imputer", SimpleImputer(strategy="median")),
        ("scaler", StandardScaler()),
        ("clf", LogisticRegression(class_weight="balanced", random_state=seed, max_iter=1000)),
    ])
    lr_pipe.fit(X_train, y_train)
    lr_train_s = round(time.perf_counter() - t0, 3)
    lr_val_prob = lr_pipe.predict_proba(X_val)[:, 1]
    lr_thresh = _select_best_threshold(y_val, lr_val_prob)
    lr_val_eval = _eval_predictions(y_val, lr_val_prob, lr_thresh)
    lr_test_eval = _eval_predictions(y_test, lr_pipe.predict_proba(X_test)[:, 1], lr_thresh)

    # 3. Random Forest
    t1 = time.perf_counter()
    rf_pipe = Pipeline([
        ("imputer", SimpleImputer(strategy="median")),
        ("clf", RandomForestClassifier(n_estimators=50, max_depth=8, class_weight="balanced", random_state=seed)),
    ])
    rf_pipe.fit(X_train, y_train)
    rf_train_s = round(time.perf_counter() - t1, 3)
    rf_val_prob = rf_pipe.predict_proba(X_val)[:, 1]
    rf_thresh = _select_best_threshold(y_val, rf_val_prob)
    rf_val_eval = _eval_predictions(y_val, rf_val_prob, rf_thresh)
    rf_test_eval = _eval_predictions(y_test, rf_pipe.predict_proba(X_test)[:, 1], rf_thresh)

    # Model selection on validation F1 (prefer LogisticRegression if within 0.02 F1)
    if rf_val_eval["f1"] > lr_val_eval["f1"] + 0.02:
        selected_name, selected_pipe, selected_thresh, selected_eval = "random_forest", rf_pipe, rf_thresh, rf_test_eval
    else:
        selected_name, selected_pipe, selected_thresh, selected_eval = "logistic_regression", lr_pipe, lr_thresh, lr_test_eval

    artifacts_dir = ROOT / "artifacts"
    artifacts_dir.mkdir(parents=True, exist_ok=True)
    model_path = artifacts_dir / "risk_model.joblib"
    joblib.dump(selected_pipe, model_path)
    sha256 = hashlib.sha256(model_path.read_bytes()).hexdigest()

    import platform
    import sklearn
    metadata = {
        "modelVersion": "risk-model-v2",
        "algorithm": selected_name,
        "featureSchemaVersion": FEATURE_SCHEMA_VERSION,
        "featureOrder": FEATURE_COLUMNS,
        "threshold": round(float(selected_thresh), 4),
        "trainingSeed": seed,
        "pythonVersion": platform.python_version(),
        "sklearnVersion": sklearn.__version__,
        "numpyVersion": np.__version__,
        "joblibVersion": joblib.__version__,
        "artifactSha256": sha256,
        "artifactBytes": model_path.stat().st_size,
        "syntheticDatasetNotice": "Trained on synthetic data only; advisory risk scoring, not real-world fraud detection.",
        "testEvaluation": selected_eval,
    }
    with open(artifacts_dir / "model_metadata.json", "w", encoding="utf-8") as f:
        json.dump(metadata, f, indent=2)

    summary = {
        "splits": {"train": len(df_train), "validation": len(df_val), "test": len(df_test)},
        "selectedModel": selected_name,
        "ruleBaselineTest": rule_eval,
        "logisticRegression": {"trainSeconds": lr_train_s, "validation": lr_val_eval, "test": lr_test_eval},
        "randomForest": {"trainSeconds": rf_train_s, "validation": rf_val_eval, "test": rf_test_eval},
    }
    with open(artifacts_dir / "evaluation_summary.json", "w", encoding="utf-8") as f:
        json.dump(summary, f, indent=2)
    return summary


if __name__ == "__main__":
    res = train_and_evaluate()
    print(json.dumps(res, indent=2))
