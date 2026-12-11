CREATE TABLE financial_reconciliation_checks (
    entity_type VARCHAR(16) NOT NULL,
    entity_id UUID NOT NULL,
    order_id UUID NOT NULL REFERENCES orders(id),
    outcome VARCHAR(64) NOT NULL,
    first_checked_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    last_checked_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    check_count BIGINT NOT NULL DEFAULT 1,
    PRIMARY KEY (entity_type, entity_id)
);
CREATE INDEX idx_financial_checks_due ON financial_reconciliation_checks(entity_type, last_checked_at);
CREATE INDEX idx_financial_checks_outcome ON financial_reconciliation_checks(outcome, last_checked_at);
