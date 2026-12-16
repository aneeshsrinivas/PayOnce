# PayOnce Phase 8 Completion Checklist

- [x] `CorrelationIdFilter` + `logback-spring.xml` (`traceId`, `spanId`, `correlationId`, injection sanitization)
- [x] `PayOnceMetrics` (payment attempts, outcomes, processor requests/latency, outbox pending, reconciliation checks/findings, auth & rate-limit)
- [x] Prometheus (`9090`), Tempo (`3200`/`4318`), Grafana (`3000`) in `docker-compose.yml` (`observability` profile)
- [x] 4 provisioned Grafana dashboards (`System & Payment Overview`, `Payment Reliability`, `Workers & Refunds`, `Financial Reconciliation`)
- [x] Alert rules in `observability/prometheus/alerts.yml`
- [x] `Phase8ObservabilityIntegrationTest` + `scripts/verify-phase8.ps1` + Phase 8 docs
