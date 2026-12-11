UPDATE financial_reconciliation_findings f
SET severity = 'HIGH'
FROM payment_attempts p
WHERE f.entity_type = 'PAYMENT'
  AND f.entity_id = p.id::text
  AND f.classification = 'PROCESSOR_NOT_FOUND_REVIEW'
  AND f.severity = 'MEDIUM'
  AND f.status IN ('OPEN', 'RECOVERING', 'MANUAL_REVIEW')
  AND p.status = 'SUCCEEDED';

ALTER TABLE financial_reconciliation_checks
    ADD COLUMN IF NOT EXISTS locked_by VARCHAR(64),
    ADD COLUMN IF NOT EXISTS locked_until TIMESTAMPTZ,
    ADD COLUMN IF NOT EXISTS fencing_token BIGINT NOT NULL DEFAULT 0;
