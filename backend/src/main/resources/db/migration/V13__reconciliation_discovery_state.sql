CREATE TABLE IF NOT EXISTS reconciliation_discovery_state (
    entity_type VARCHAR(32) PRIMARY KEY,
    next_cursor VARCHAR(128) NOT NULL DEFAULT '0',
    updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

INSERT INTO reconciliation_discovery_state (entity_type, next_cursor)
VALUES ('PAYMENT', '0'), ('REFUND', '0')
ON CONFLICT (entity_type) DO NOTHING;
