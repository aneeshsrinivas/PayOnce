# PayOnce Metrics Catalog

| Metric | Type | Labels | Meaning |
|---|---|---|---|
| `payonce_payments_attempts_initiated_total` | Counter | `simulate_mode` | Payment attempts initiated |
| `payonce_payments_outcomes_total` | Counter | `outcome` | Payment outcomes recorded |
| `payonce_processor_requests_total` | Counter | `operation`, `outcome` | Mock processor HTTP calls |
| `payonce_processor_latency_seconds` | Timer | `operation` | Processor call latency |
| `payonce_outbox_pending` | Gauge | — | Current pending outbox tasks |
| `payonce_reconciliation_findings_open` | Gauge | — | Current open reconciliation findings |
| `payonce_security_auth_total` | Counter | `outcome` | Authentication & authorization events |
| `payonce_security_rate_limit_rejected_total` | Counter | `policy` | HTTP 429 rate-limit rejections |
