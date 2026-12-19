"""Versioned request/response contracts for PayOnce Risk Engine."""
import math
from typing import List, Optional
from pydantic import BaseModel, Field, field_validator

FEATURE_SCHEMA_VERSION = "risk-features-v1"
FEATURE_ORDER = [
    "amount_paise",
    "recent_attempt_count_5m",
    "recent_failed_attempt_count_1h",
    "recent_failure_ratio",
    "amount_to_average_ratio",
    "seconds_since_previous_attempt",
    "history_available",
]


class RiskFeatures(BaseModel):
    amountPaise: int = Field(..., ge=2000, le=20000000)
    recentAttemptCount5m: int = Field(..., ge=0, le=10000)
    recentFailedAttemptCount1h: int = Field(..., ge=0, le=10000)
    recentFailureRatio: float = Field(..., ge=0.0, le=1.0)
    amountToAverageRatio: float = Field(..., ge=0.0, le=1000.0)
    secondsSincePreviousAttempt: float = Field(..., ge=0.0, le=86400.0)
    historyAvailable: bool

    @field_validator("recentFailureRatio", "amountToAverageRatio", "secondsSincePreviousAttempt")
    @classmethod
    def check_finite(cls, v: float) -> float:
        if not math.isfinite(v):
            raise ValueError("Feature value must be finite")
        return v


class RiskScoreRequest(BaseModel):
    featureSchemaVersion: str
    features: RiskFeatures


class FeatureContribution(BaseModel):
    feature: str
    value: float
    contribution: float


class RiskScoreResponse(BaseModel):
    assessmentStatus: str
    assessmentMode: str
    modelVersion: str
    featureSchemaVersion: str
    riskScore: float
    riskBand: str
    ruleScore: int
    reasonCodes: List[str]
    topContributions: List[FeatureContribution] = Field(default_factory=list)


class HealthResponse(BaseModel):
    status: str
    modelLoaded: bool
    modelVersion: Optional[str] = None
    featureSchemaVersion: str
    error: Optional[str] = None


class ModelInfoResponse(BaseModel):
    modelVersion: str
    algorithm: str
    featureSchemaVersion: str
    threshold: float
    trainingSeed: int
    syntheticDatasetNotice: str
