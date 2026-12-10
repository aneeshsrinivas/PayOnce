ALTER TABLE refunds
    ADD COLUMN IF NOT EXISTS external_operation_id VARCHAR(128),
    ADD COLUMN IF NOT EXISTS provider VARCHAR(32) NOT NULL DEFAULT 'MOCK',
    ADD COLUMN IF NOT EXISTS currency VARCHAR(3) NOT NULL DEFAULT 'INR',
    ADD COLUMN IF NOT EXISTS processor_ref VARCHAR(128),
    ADD COLUMN IF NOT EXISTS submission_started_at TIMESTAMPTZ,
    ADD COLUMN IF NOT EXISTS last_verified_status VARCHAR(32),
    ADD COLUMN IF NOT EXISTS last_verified_at TIMESTAMPTZ,
    ADD COLUMN IF NOT EXISTS simulate_mode VARCHAR(32) NOT NULL DEFAULT 'SUCCESS';

CREATE UNIQUE INDEX IF NOT EXISTS idx_refunds_ext_op_unique
    ON refunds(external_operation_id)
    WHERE external_operation_id IS NOT NULL;

CREATE UNIQUE INDEX IF NOT EXISTS idx_outbox_active_refund_task
    ON outbox_tasks(aggregate_id, task_type)
    WHERE aggregate_type = 'REFUND' AND status IN ('PENDING', 'ESCALATED');
