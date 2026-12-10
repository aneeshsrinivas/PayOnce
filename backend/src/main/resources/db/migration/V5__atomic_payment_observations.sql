-- V5: Track original accepted payment attempt on orders and enrich transition_logs
ALTER TABLE orders
    ADD COLUMN accepted_attempt_id UUID REFERENCES payment_attempts(id);

ALTER TABLE transition_logs
    ADD COLUMN observation_source VARCHAR(32),
    ADD COLUMN correlation_id VARCHAR(64);
