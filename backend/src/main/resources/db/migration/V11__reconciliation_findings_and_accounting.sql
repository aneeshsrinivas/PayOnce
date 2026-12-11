CREATE TABLE IF NOT EXISTS financial_reconciliation_findings (
    id UUID PRIMARY KEY,
    entity_type VARCHAR(32) NOT NULL,
    entity_id VARCHAR(128) NOT NULL,
    order_id UUID,
    classification VARCHAR(64) NOT NULL,
    severity VARCHAR(16) NOT NULL,
    first_detected_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    last_detected_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    detection_count INT NOT NULL DEFAULT 1,
    status VARCHAR(32) NOT NULL DEFAULT 'OPEN',
    resolved_at TIMESTAMPTZ,
    resolution_reason TEXT,
    evidence_summary TEXT,
    retry_count INT NOT NULL DEFAULT 0,
    next_retry_at TIMESTAMPTZ,
    correlation_id VARCHAR(128)
);

CREATE UNIQUE INDEX IF NOT EXISTS idx_findings_active_unique
    ON financial_reconciliation_findings(entity_type, entity_id, classification)
    WHERE status IN ('OPEN', 'RECOVERING', 'MANUAL_REVIEW');

CREATE TABLE IF NOT EXISTS order_financial_summaries (
    order_id UUID PRIMARY KEY REFERENCES orders(id),
    expected_amount_paise BIGINT NOT NULL,
    distinct_collections_count INT NOT NULL DEFAULT 0,
    gross_collected_paise BIGINT NOT NULL DEFAULT 0,
    successful_refunds_count INT NOT NULL DEFAULT 0,
    refunded_paise BIGINT NOT NULL DEFAULT 0,
    net_collected_paise BIGINT NOT NULL DEFAULT 0,
    classification VARCHAR(32) NOT NULL,
    accepted_attempt_id UUID,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);
