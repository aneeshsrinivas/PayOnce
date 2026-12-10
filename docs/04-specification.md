# 04 — Specification: Functional & Non-Functional Requirements

## 4.1 Functional Requirements (FR)

| ID | Requirement | Priority | Source |
| :--- | :--- | :--- | :--- |
| **FR-01** | Create an order with `amount_paise` (2000–200000), `stall_id`, `currency='INR'`, 15m `expires_at`, and client `Idempotency-Key`. | Must | UC1 |
| **FR-02** | Return existing order & attempt if `Idempotency-Key` is replayed with identical payload; return `422` if payload differs. | Must | F2, UC2 |
| **FR-03** | Create `PaymentAttempt` with server-generated `payment_id` and Outbox task in one DB transaction before calling processor. | Must | F1, F7 |
| **FR-04** | Provide `GET /v1/orders/{order_id}` returning order state, expiry, and latest attempt status. | Must | UC2 |
| **FR-05** | Poll processor for an attempt's status using known `payment_id` (`force_sync`). | Must | F1, F3 |
| **FR-06** | Receive webhooks; verify HMAC signature (constant-time) + timestamp replay window; deduplicate by `event_id`. | Must | F4, F5 |
| **FR-07** | Apply all state transitions atomically via central Transition Engine (`SELECT ... FOR UPDATE`); reject invalid transitions. | Must | F4, UC5 |
| **FR-08** | Enforce at most one active `PENDING` attempt per order via partial unique index + lock; return `409` on concurrent attempt. | Must | F6, UC4 |
| **FR-09** | Detect a second `SUCCEEDED` payment for a `PAID` order and create a durable `Refund` task for the duplicate amount within 60s. | Must | F8, UC6 |
| **FR-10** | Run reconciliation scan every 30s; move expired `PENDING` orders to `NEEDS_RECONCILIATION`; escalate at 60m. | Must | F7, UC7 |
| **FR-11** | Compute pre-submission fraud features per synthetic payer hash and produce risk score (`ALLOW` / `HOLD`). | Should | UC8 |
| **FR-12** | Hold flagged payments (`HELD`) for authorized admin review (`release` or `cancel`); do not auto-block. | Should | UC8, UC9 |
| **FR-13** | Expose Prometheus metrics (`/actuator/prometheus`): attempts, timeouts, duplicates prevented, pending duration. | Should | O3, O5 |
| **FR-14** | Log every transition in `transition_logs` with `order_id`, `attempt_id`, `from_state`, `to_state`, `trigger`, `actor`, UTC timestamp. | Must | Audit |
| **FR-15** | Customer UI shows `"Checking your payment. Please do not pay again."`, disables Pay, and polls with 2s/4s/8s/16s/30s + jitter. | Must | F3, F6 |

---

## 4.2 Non-Functional Requirements (NFR)

| ID | Category | Requirement | Verification |
| :--- | :--- | :--- | :--- |
| **NFR-01** | Correctness | `0` orders with 2+ net successful payments in forced-timeout suite (`N = 100`). | Experiment E1 |
| **NFR-02** | Correctness | `0` invalid state transitions in concurrency storm (`N = 10,000` races). | Experiment E2 |
| **NFR-03** | Idempotency | Replaying every create request 3x produces exactly 1 order and 1 attempt. | Experiment E3 |
| **NFR-04** | Latency | `POST /v1/orders` p95 < 300 ms (excluding processor calls) at 50 concurrent VUs. | Load test L1 (k6) |
| **NFR-05** | Recovery | Stuck `PENDING` orders resolved via 30s scan; escalated at 60m. | Experiment E4 |
| **NFR-06** | Security | Invalid webhook signatures rejected (`401`) with zero state change; RBAC & merchant isolation enforced. | Security tests |
| **NFR-07** | Security | No secrets in repo; Gitleaks + OWASP Dependency-Check pass in CI. | CI pipeline |
| **NFR-08** | Privacy | Synthetic identifiers only; salted hashes for payer IDs; no real PII. | Code & log review |
| **NFR-09** | Observability | Trace IDs on transitions/external calls; Prometheus + Grafana dashboards. | Manual + screenshot |
| **NFR-10** | Reproducibility | Every experiment runs from one command and writes `results/*.json` with seed & config. | Re-run check |
| **NFR-11** | Maintainability | >= 90% line/branch coverage on Transition Engine and idempotency logic. | JaCoCo / Maven |
| **NFR-12** | Availability (sim) | Service recovers from mid-flow crash (`N = 50`) with `0` lost committed orders. | Experiment E5 |
