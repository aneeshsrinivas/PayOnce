ALTER TABLE payment_attempts
    ADD COLUMN IF NOT EXISTS poll_fencing_token BIGINT NOT NULL DEFAULT 0;
