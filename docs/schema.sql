-- PayOnce PostgreSQL 16 Schema (Flyway V1 baseline)
-- All monetary values are integer paise (BIGINT). All timestamps are UTC (TIMESTAMPTZ).

CREATE TABLE orders (
    id UUID PRIMARY KEY,
    stall_id VARCHAR(64) NOT NULL,
    amount_paise BIGINT NOT NULL CHECK (amount_paise BETWEEN 2000 AND 200000),
    currency VARCHAR(3) NOT NULL DEFAULT 'INR' CHECK (currency = 'INR'),
    status VARCHAR(32) NOT NULL,
    idempotency_key VARCHAR(128) NOT NULL,
    request_hash VARCHAR(64) NOT NULL,
    expires_at TIMESTAMPTZ NOT NULL,
    escalated_at TIMESTAMPTZ,
    version BIGINT NOT NULL DEFAULT 0,
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    CONSTRAINT uq_orders_stall_idempotency UNIQUE (stall_id, idempotency_key)
);

CREATE INDEX idx_orders_stall_status ON orders (stall_id, status);
CREATE INDEX idx_orders_expires_at ON orders (expires_at) WHERE status IN ('CREATED', 'PENDING');

CREATE TABLE payment_attempts (
    id UUID PRIMARY KEY,
    order_id UUID NOT NULL REFERENCES orders(id),
    processor_ref VARCHAR(128),
    status VARCHAR(32) NOT NULL,
    amount_paise BIGINT NOT NULL CHECK (amount_paise BETWEEN 2000 AND 200000),
    payer_hash VARCHAR(64),
    failure_reason VARCHAR(255),
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

-- Enforces at most ONE active unresolved attempt per order at the database level
CREATE UNIQUE INDEX uq_one_active_attempt_per_order
    ON payment_attempts (order_id)
    WHERE status IN ('INITIATED', 'PENDING', 'UNKNOWN');

CREATE TABLE outbox_tasks (
    id UUID PRIMARY KEY,
    aggregate_type VARCHAR(32) NOT NULL,
    aggregate_id UUID NOT NULL,
    task_type VARCHAR(64) NOT NULL,
    payload JSONB NOT NULL,
    status VARCHAR(32) NOT NULL DEFAULT 'PENDING',
    retry_count INT NOT NULL DEFAULT 0,
    locked_by VARCHAR(64),
    locked_until TIMESTAMPTZ,
    next_retry_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE INDEX idx_outbox_pending ON outbox_tasks (status, next_retry_at) WHERE status = 'PENDING';

CREATE TABLE webhook_events (
    id BIGSERIAL PRIMARY KEY,
    provider VARCHAR(32) NOT NULL,
    event_id VARCHAR(128) NOT NULL,
    payload_hash VARCHAR(64) NOT NULL,
    received_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    processed_at TIMESTAMPTZ,
    result VARCHAR(64) NOT NULL,
    CONSTRAINT uq_webhook_provider_event UNIQUE (provider, event_id)
);

CREATE TABLE refunds (
    id UUID PRIMARY KEY,
    order_id UUID NOT NULL REFERENCES orders(id),
    payment_attempt_id UUID NOT NULL REFERENCES payment_attempts(id),
    amount_paise BIGINT NOT NULL CHECK (amount_paise > 0),
    reason VARCHAR(128) NOT NULL,
    status VARCHAR(32) NOT NULL,
    processor_refund_ref VARCHAR(128),
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    CONSTRAINT uq_refund_per_attempt_reason UNIQUE (payment_attempt_id, reason)
);

CREATE TABLE transition_logs (
    id BIGSERIAL PRIMARY KEY,
    order_id UUID NOT NULL REFERENCES orders(id),
    attempt_id UUID,
    from_state VARCHAR(32) NOT NULL,
    to_state VARCHAR(32) NOT NULL,
    trigger_event VARCHAR(64) NOT NULL,
    actor VARCHAR(64) NOT NULL,
    trace_id VARCHAR(64),
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE INDEX idx_transition_logs_order ON transition_logs (order_id, created_at);
