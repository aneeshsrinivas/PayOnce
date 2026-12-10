-- V6: Conservative historical PAID order recovery
-- 1. Associate accepted_attempt_id ONLY when exactly 1 SUCCEEDED attempt with matching amount exists
UPDATE orders o
SET accepted_attempt_id = sub.attempt_id
FROM (
    SELECT pa.order_id, MIN(pa.id::text)::uuid AS attempt_id
    FROM payment_attempts pa
    JOIN orders o2 ON o2.id = pa.order_id
    WHERE o2.status = 'PAID'
      AND o2.accepted_attempt_id IS NULL
      AND pa.status = 'SUCCEEDED'
      AND pa.amount_paise = o2.amount_paise
    GROUP BY pa.order_id
    HAVING COUNT(*) = 1
) sub
WHERE o.id = sub.order_id;

-- 2. Escalate remaining ambiguous historical PAID orders (0 or >1 SUCCEEDED attempts)
INSERT INTO reconciliation_alerts (id, order_id, alert_type, severity, reason, status)
SELECT gen_random_uuid(), o.id, 'HISTORICAL_PAID_AMBIGUOUS', 'MEDIUM',
       'Historical PAID order has 0 or multiple SUCCEEDED attempts; manual review required', 'OPEN'
FROM orders o
WHERE o.status = 'PAID'
  AND o.accepted_attempt_id IS NULL
ON CONFLICT (order_id, alert_type) DO NOTHING;
