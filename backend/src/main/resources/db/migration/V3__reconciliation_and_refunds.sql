-- V3: Polling schedule, reconciliation alerts, and 60m escalation support
ALTER TABLE payment_attempts
    ADD COLUMN next_poll_at TIMESTAMPTZ,
    ADD COLUMN poll_count INT NOT NULL DEFAULT 0;

CREATE INDEX idx_attempts_next_poll ON payment_attempts (status, next_poll_at)
    WHERE status IN ('PENDING', 'UNKNOWN');

CREATE TABLE reconciliation_alerts (
    id UUID PRIMARY KEY,
    order_id UUID NOT NULL REFERENCES orders(id),
    payment_attempt_id UUID REFERENCES payment_attempts(id),
    refund_id UUID REFERENCES refunds(id),
    alert_type VARCHAR(64) NOT NULL,
    severity VARCHAR(16) NOT NULL,
    reason VARCHAR(255) NOT NULL,
    status VARCHAR(32) NOT NULL DEFAULT 'OPEN',
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    last_checked_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    resolved_at TIMESTAMPTZ,
    resolution_notes VARCHAR(255),
    CONSTRAINT uq_recon_alert_order_type UNIQUE (order_id, alert_type)
);
