CREATE TABLE IF NOT EXISTS reliability_lab_runs (
    id UUID PRIMARY KEY,
    merchant_id UUID NOT NULL,
    scenario_type VARCHAR(64) NOT NULL,
    order_id UUID NOT NULL,
    payment_attempt_id UUID NOT NULL,
    amount_paise BIGINT NOT NULL,
    provider VARCHAR(32) NOT NULL DEFAULT 'MOCK',
    verdict VARCHAR(32) NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    completed_at TIMESTAMPTZ NULL
);

CREATE INDEX IF NOT EXISTS idx_reliability_lab_runs_merchant_created
    ON reliability_lab_runs (merchant_id, created_at DESC);
