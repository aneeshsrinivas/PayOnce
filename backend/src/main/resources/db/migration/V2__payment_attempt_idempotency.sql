-- V2: Add attempt-level idempotency, external operation ID, and SUBMITTING state
ALTER TABLE payment_attempts
    ADD COLUMN idempotency_key VARCHAR(128),
    ADD COLUMN external_operation_id VARCHAR(128),
    ADD COLUMN simulate_mode VARCHAR(32);

CREATE UNIQUE INDEX uq_attempt_order_idempotency
    ON payment_attempts (order_id, idempotency_key)
    WHERE idempotency_key IS NOT NULL;

DROP INDEX IF EXISTS uq_one_active_attempt_per_order;
CREATE UNIQUE INDEX uq_one_active_attempt_per_order
    ON payment_attempts (order_id)
    WHERE status IN ('INITIATED', 'SUBMITTING', 'PENDING', 'UNKNOWN');
