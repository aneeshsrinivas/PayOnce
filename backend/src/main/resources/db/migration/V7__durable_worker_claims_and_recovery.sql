-- V7: Durable worker fencing tokens, submission-started markers, and polling claims
ALTER TABLE outbox_tasks
    ADD COLUMN fencing_token BIGINT NOT NULL DEFAULT 0,
    ADD COLUMN last_error VARCHAR(128);

ALTER TABLE payment_attempts
    ADD COLUMN submission_started_at TIMESTAMPTZ,
    ADD COLUMN poll_locked_by VARCHAR(64),
    ADD COLUMN poll_locked_until TIMESTAMPTZ;

CREATE INDEX idx_attempts_poll_claim ON payment_attempts (status, next_poll_at, poll_locked_until)
    WHERE status IN ('PENDING', 'UNKNOWN');
