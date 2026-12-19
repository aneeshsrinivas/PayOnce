CREATE TABLE IF NOT EXISTS risk_assessments (
    id UUID PRIMARY KEY,
    merchant_id UUID NOT NULL,
    order_id UUID NOT NULL,
    payment_attempt_id UUID NOT NULL,
    amount_paise BIGINT NOT NULL,
    assessment_status VARCHAR(32) NOT NULL CHECK (assessment_status IN ('COMPLETED', 'UNAVAILABLE')),
    assessment_mode VARCHAR(32) NOT NULL,
    risk_score DOUBLE PRECISION NULL CHECK (risk_score IS NULL OR (risk_score >= 0.0 AND risk_score <= 100.0)),
    risk_band VARCHAR(16) NULL CHECK (risk_band IS NULL OR risk_band IN ('LOW', 'MEDIUM', 'HIGH')),
    rule_score INT NULL,
    model_version VARCHAR(64) NULL,
    feature_schema_version VARCHAR(64) NOT NULL,
    reason_codes TEXT NOT NULL DEFAULT '[]',
    error_category VARCHAR(64) NULL,
    assessed_at TIMESTAMPTZ NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    CONSTRAINT uq_risk_assessment_attempt UNIQUE (payment_attempt_id, feature_schema_version)
);

CREATE INDEX IF NOT EXISTS idx_risk_assessments_merchant_assessed
    ON risk_assessments (merchant_id, assessed_at DESC);

CREATE INDEX IF NOT EXISTS idx_risk_assessments_merchant_band
    ON risk_assessments (merchant_id, risk_band);

CREATE INDEX IF NOT EXISTS idx_risk_assessments_order
    ON risk_assessments (order_id);
