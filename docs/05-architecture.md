# 05 — Architecture & Resource-Conscious Implementation Roadmap

## 5.1 Modular Monolith Architecture (Java 21 + Spring Boot)
PayOnce is structured as a **resource-conscious modular monolith** with strict package boundaries:
- `orders`: Order creation, `Idempotency-Key` + `request_hash` validation, 15m expiry.
- `attempts`: Payment attempt creation, partial unique index enforcement, `force_sync`.
- `transitions`: **Central Transition Engine** — the *only* module permitted to mutate `orders.status` using `SELECT ... FOR UPDATE`.
- `outbox`: Transactional outbox publisher & retry worker.
- `webhooks`: HMAC signature verification, replay-window check, `event_id` deduplication.
- `reconciliation`: 30s background scanner, `NEEDS_RECONCILIATION` handling, 60m escalation.
- `refunds`: Durable refund tasks for duplicate successful payments.
- `processor`: Port/Adapter interface (`PaymentProcessorClient`) with `MockProcessorAdapter` (Stage 1–2) and `HyperswitchAdapter` (Stage 3).
- `fraud`: Pre-submission rules + ML scoring hook (Stage 4).
- `admin`: RBAC-protected hold release/cancel and escalation review.

## 5.2 Staged, RAM-Conscious Roadmap (8 GB Windows Host)
- **Stage 1 (Lightweight Local):** Java 21 + Spring Boot + PostgreSQL 16 (Docker) + Independent HTTP Mock Processor + minimal React/TS/Vite customer screen.
- **Stage 2 (Reliability Infrastructure):** Redis 7 (rate limiting), Toxiproxy (fault injection), Outbox/Reconciliation/Refund workers, Concurrency Storm (`E2`), Crash Recovery (`E5`), Replay (`E3`), Timeout (`E1`).
- **Stage 3 (Hyperswitch Integration):** Evaluate Hyperswitch Docker vs. hosted sandbox feasibility; verify `force_sync` & refund idempotency contracts; implement `HyperswitchAdapter`.
- **Stage 4 (Observability, Fraud & Deployment):** Prometheus + Grafana (Docker Compose profile), Python (`pandas`, `scikit-learn`) synthetic fraud model (`E7`), Vercel (frontend) + Railway (backend) deployment.
