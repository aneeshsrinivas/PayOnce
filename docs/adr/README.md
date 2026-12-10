# Architecture Decision Records (ADRs)

| ID | Decision | Summary & Trade-off |
| :--- | :--- | :--- |
| **ADR-01** | Client-generated per-order `Idempotency-Key` | Client generates key before first request so network-dropped retries (`F2`) return the same order. Reusing key with different payload returns `422`. |
| **ADR-02** | Pessimistic row lock (`SELECT ... FOR UPDATE`) | Primary concurrency control for Transition Engine; benchmarked against atomic conditional `UPDATE` in `E2`. Row locks are **never** held during external processor HTTP calls. |
| **ADR-03** | Webhook fast-path + Backoff Poll authority | Webhooks provide low-latency updates; client/server polling (`2s, 4s, 8s, 16s, 30s` + jitter) + `force_sync` resolves unknown outcomes on timeout. |
| **ADR-04** | PostgreSQL Transactional Outbox | Persists `PaymentAttempt` and `outbox_tasks` in one DB transaction to prevent orphaned payments on mid-flow crashes (`F7`). |
| **ADR-05** | Durable Auto-Refund Policy | Duplicate `SUCCEEDED` payments on `PAID` orders trigger a durable `Refund` task within 60s for the duplicate amount only; order remains `PAID`. |
| **ADR-06** | Fraud Rules First, ML Second; Hold not Block | Pre-submission scoring holds suspicious orders (`HELD`) for authorized review rather than auto-blocking, avoiding false-positive lost sales. |
| **ADR-07** | Money as Integer Paise (`BIGINT`) | Eliminates floating-point rounding errors; enforces `2000 <= amount_paise <= 200000` (INR 20–2,000) at API and DB levels. |
| **ADR-08** | Mock-first payment integration | Independent HTTP Mock Processor in Stage 1–2 before Hyperswitch in Stage 3, respecting 8 GB RAM limit. |
| **ADR-09** | Modular monolith architecture | Single Spring Boot 3.x deployable with strict package boundaries; avoids microservices/Kafka overhead. |
| **ADR-10** | Vercel frontend & Railway backend | Low-cost cloud deployment with environment-based secrets and public HTTPS webhook endpoint. |
| **ADR-11** | Entirely synthetic transaction data | No real UPI VPAs, cards, or PII; salted hashes for synthetic payer IDs in fraud scoring. |
| **ADR-12** | Reconciliation & manual escalation | 30s background reconciliation scan; unresolved orders after 15m move to `NEEDS_RECONCILIATION`; 60m manual escalation. |
