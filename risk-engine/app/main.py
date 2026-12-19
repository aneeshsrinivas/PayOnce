"""FastAPI inference service for PayOnce Risk Intelligence."""
import math
from contextlib import asynccontextmanager
from typing import List, Optional
import numpy as np
from fastapi import FastAPI, HTTPException, Response

from app.model_loader import LoadedModel, load_trusted_artifact
from app.rules import evaluate_rules
from app.schemas import (
    FEATURE_ORDER,
    FEATURE_SCHEMA_VERSION,
    FeatureContribution,
    HealthResponse,
    ModelInfoResponse,
    RiskScoreRequest,
    RiskScoreResponse,
)

_loaded: Optional[LoadedModel] = None
_load_error: Optional[str] = None


def _reload_model() -> None:
    global _loaded, _load_error
    try:
        _loaded = load_trusted_artifact()
        _load_error = None
    except Exception as exc:
        _loaded = None
        _load_error = str(exc)


@asynccontextmanager
async def lifespan(_app: FastAPI):
    _reload_model()
    yield


app = FastAPI(title="PayOnce Risk Engine", version="1.0.0", lifespan=lifespan)


@app.get("/health", response_model=HealthResponse)
def health(response: "Response") -> HealthResponse:
    if _loaded is None:
        response.status_code = 503
        return HealthResponse(
            status="DEGRADED",
            modelLoaded=False,
            modelVersion=None,
            featureSchemaVersion=FEATURE_SCHEMA_VERSION,
            error=_load_error or "Model not loaded",
        )
    try:
        probe = np.array([[50000.0, 2.0, 0.0, 0.0, 1.2, 3600.0, 1.0]], dtype=np.float64)
        prob = float(_loaded.pipeline.predict_proba(probe)[0][1])
        if not math.isfinite(prob):
            raise ValueError("Nonfinite probe prediction")
    except Exception as exc:
        response.status_code = 503
        return HealthResponse(
            status="DEGRADED",
            modelLoaded=False,
            modelVersion=_loaded.metadata.get("modelVersion"),
            featureSchemaVersion=FEATURE_SCHEMA_VERSION,
            error=f"Model readiness probe failed: {exc.__class__.__name__}",
        )
    return HealthResponse(
        status="UP",
        modelLoaded=True,
        modelVersion=_loaded.metadata.get("modelVersion", "risk-model-v1"),
        featureSchemaVersion=FEATURE_SCHEMA_VERSION,
    )


@app.get("/model-info", response_model=ModelInfoResponse)
def model_info() -> ModelInfoResponse:
    if _loaded is None:
        raise HTTPException(status_code=503, detail="Model artifact unavailable")
    meta = _loaded.metadata
    return ModelInfoResponse(
        modelVersion=meta["modelVersion"],
        algorithm=meta["algorithm"],
        featureSchemaVersion=meta["featureSchemaVersion"],
        threshold=float(meta["threshold"]),
        trainingSeed=int(meta["trainingSeed"]),
        syntheticDatasetNotice=meta.get(
            "syntheticDatasetNotice",
            "Trained on synthetic data only; advisory risk scoring, not real-world fraud detection.",
        ),
    )


def _compute_contributions(pipeline, x_row: np.ndarray) -> List[FeatureContribution]:
    """Compute per-feature linear contributions when LogisticRegression is used."""
    try:
        scaler = pipeline.named_steps.get("scaler")
        clf = pipeline.named_steps.get("clf")
        if scaler is None or clf is None or not hasattr(clf, "coef_"):
            return []
        x_scaled = scaler.transform(x_row)[0]
        coefs = clf.coef_[0]
        contribs = [
            FeatureContribution(
                feature=FEATURE_ORDER[i],
                value=float(x_row[0, i]),
                contribution=round(float(x_scaled[i] * coefs[i]), 4),
            )
            for i in range(len(FEATURE_ORDER))
        ]
        contribs.sort(key=lambda c: abs(c.contribution), reverse=True)
        return contribs[:4]
    except Exception:
        return []


@app.post("/v1/risk/score", response_model=RiskScoreResponse)
def score_transaction(req: RiskScoreRequest) -> RiskScoreResponse:
    if req.featureSchemaVersion != FEATURE_SCHEMA_VERSION:
        raise HTTPException(
            status_code=400,
            detail=f"Unsupported featureSchemaVersion: {req.featureSchemaVersion}",
        )
    if _loaded is None:
        raise HTTPException(status_code=503, detail="Model artifact unavailable")

    f = req.features
    x_row = np.array(
        [[
            float(f.amountPaise),
            float(f.recentAttemptCount5m),
            float(f.recentFailedAttemptCount1h),
            float(f.recentFailureRatio),
            float(f.amountToAverageRatio),
            float(f.secondsSincePreviousAttempt),
            1.0 if f.historyAvailable else 0.0,
        ]],
        dtype=np.float64,
    )

    try:
        prob = float(_loaded.pipeline.predict_proba(x_row)[0][1])
    except Exception as exc:
        raise HTTPException(status_code=500, detail="Inference execution failed") from exc

    if not math.isfinite(prob) or prob < 0.0 or prob > 1.0:
        raise HTTPException(status_code=500, detail="Invalid nonfinite model output")

    risk_score = round(prob * 100.0, 2)
    threshold = float(_loaded.metadata.get("threshold", 0.5)) * 100.0
    if risk_score >= max(threshold, 60.0):
        risk_band = "HIGH"
    elif risk_score >= 30.0:
        risk_band = "MEDIUM"
    else:
        risk_band = "LOW"

    rule_score, _rule_band, reason_codes = evaluate_rules(f)
    contribs = _compute_contributions(_loaded.pipeline, x_row)

    return RiskScoreResponse(
        assessmentStatus="COMPLETED",
        assessmentMode="ML_WITH_RULES",
        modelVersion=_loaded.metadata["modelVersion"],
        featureSchemaVersion=FEATURE_SCHEMA_VERSION,
        riskScore=risk_score,
        riskBand=risk_band,
        ruleScore=rule_score,
        reasonCodes=reason_codes,
        topContributions=contribs,
    )
