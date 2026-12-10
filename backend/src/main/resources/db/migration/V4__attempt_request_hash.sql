-- V4: Add canonical request_hash to payment_attempts for conflicting idempotency key detection
ALTER TABLE payment_attempts
    ADD COLUMN request_hash VARCHAR(64);
