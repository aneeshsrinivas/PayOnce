# PayOnce Operational Runbook

- **Backend Unavailable (`PayOnceBackendDown`):** Check `http://localhost:8080/v1/health`, Spring Boot logs, and PostgreSQL (`pg_isready`). Never delete financial tables.
- **Outbox Backlog (`PayOnceOutboxBacklogGrowing`):** Inspect `outbox_tasks` `status IN ('PENDING','ESCALATED')` and `mock-processor` `/health`.
- **Open Reconciliation Findings (`PayOnceOpenReconciliationFindings`):** Inspect `financial_reconciliation_findings` and `order_financial_summaries`; verify processor ledger via `/v1/merchant/reconciliation/findings`.
- **Telemetry Outage:** If Tempo/Prometheus is down, payment processing continues unaffected; restart `docker compose --profile observability up -d`.
