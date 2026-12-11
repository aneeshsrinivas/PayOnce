# PayOnce Defect Register

| ID | Component | Description | Severity | Status | Fix / Evidence |
| :--- | :--- | :--- | :--- | :--- | :--- |
| **DEF-01** | `frontend/src/App.tsx` | `Pay Now (Sandbox)` button remained visible/clickable after `PAID`, creating a new order on click. | High | **Fixed** | Removed Pay button when `orderStatus === 'PAID'`; added explicit `New Checkout` button (`data-testid="new-checkout-button"`). |
| **DEF-02** | `frontend/src/App.tsx` | Page refresh (`Ctrl+R`) or tab reopen lost `orderId` and `orderStatus`. | High | **Fixed** | Persisted `payonce_active_checkout` in `localStorage` and recovered `GET /v1/orders/{orderId}` on mount. |
| **DEF-03** | `frontend/src/App.tsx` | Rapid double-click could fire two `createAndPay` calls before React state updated. | Medium | **Fixed** | Added synchronous `inFlightRef` guard in `createAndPay`. |
| **DEF-04** | `mock-processor/app.py` | `/tmp/mock_ledger.json` was ephemeral on container recreation and lacked transactional locking. | Medium | **Fixed** | Replaced with SQLite (`/data/mock_ledger.db`) on persistent Docker volume `mockdata`. |
| **DEF-005** | `frontend/src/App.tsx` | Order `Idempotency-Key` persisted only after `POST /v1/orders` response. | High | **Fixed** | Generated and persisted `orderIdempotencyKey` in `localStorage` before `POST /v1/orders`. |
| **DEF-006** | `frontend/src/App.tsx` | Payment initiation `Idempotency-Key` regenerated on every request. | High | **Fixed** | Persisted `attemptIdempotencyKey` in `localStorage` before `POST /attempts`; reused across retries/refreshes. |
| **DEF-007** | `frontend/src/App.tsx` | Pay button only disabled for `PENDING`/`PAID`, leaving `HELD`/`EXPIRED`/`NEEDS_RECONCILIATION` clickable. | High | **Fixed** | Replaced with explicit `PAY_ALLOWED_STATES` (`CREATED`, `FAILED`) allowlist. |
| **DEF-008** | `frontend/src/App.tsx` | Polling stopped on `NEEDS_RECONCILIATION` and failed to recover if mount fetch failed. | High | **Fixed** | Added `POLL_STATES` (`PENDING`, `NEEDS_RECONCILIATION`), mount-failure recovery, and `checkoutEpochRef` cancellation. |
| **DEF-009** | `PaymentAttemptService.java` | Fraud `HOLD` threw `ResponseStatusException` inside `@Transactional`, rolling back `HELD`. | Critical | **Fixed** | Returned structured `AttemptOutcome` from `@Transactional`; controller maps to HTTP `409` after commit. |
| **DEF-010** | `PaymentAttemptService.java` | Expiry only checked `CREATED` and rolled back `EXPIRED` on throw. | High | **Fixed** | Enforced 15m expiry for all states (`CREATED`, `FAILED`, `HELD`, `PENDING`) and committed `EXPIRED` durably. |
| **DEF-011** | `PaymentAttemptService.java` | Missing non-blank `Idempotency-Key` validation, `request_hash` check, and strict `FAILED` retry guard. | High | **Fixed** | Added `V4__attempt_request_hash.sql`, `400` on blank key, `422` on payload mismatch, and strict `FAILED` guard. |

## Phase 4A Checkpoint (2026-12-10)
- **DEF-049 (Submission marker fencing):** FIXED & TESTED (`OutboxWorker` `EXISTS` ownership check; `staleWorkerCannotSetSubmissionMarkerAfterOwnershipLoss`).
- **DEF-050 (Outbox completion semantics):** FIXED & TESTED (`OutboxWorker` excludes `STALE_IGNORED`/`REJECTED_EVIDENCE` and terminal `HTTP_404` replay).
- **DEF-051 (Atomic escalation):** FIXED & TESTED (`TransactionTemplate` in `OutboxWorker.escalateTaskFenced`; `escalationRollsBackWhenAlertInsertFailsAndRecoversOnRetry`, `atomicEscalationCreatesOneAlert`).
- **DEF-052 (Polling claim-generation protection):** FIXED & TESTED (`V8` `poll_fencing_token` + `StatusPollingWorker`; `pollingFencingTokenPreventsStaleScheduleOverwrite`).
- **DEF-053 (Provider identity validation):** FIXED & TESTED (`TransitionEngine` enforces `"MOCK"`; `transitionEngineValidatesProviderOpRefAmountAndOldAttempts`).
- **DEF-054 (Transport uncertainty vs. processor evidence):** FIXED & TESTED (`TransitionEngine` separates `UNKNOWN`/`TEMPORARY_UNAVAILABLE` from authoritative `PENDING`).
- **DEF-055 (Duplicate collection audit deduplication & refund recovery):** FIXED & TESTED (`TransitionEngine` + `RefundService`; `duplicateRefundObligationRecoveredAndIdempotent`).
- **DEF-062 (Webhook evidence hardening & rollback):** FIXED & TESTED (`WebhookService` removes `"MOCK"` fallback; `webhookRejectsMissingProviderAndInvalidUuid`, `webhookRollsBackOnFailureAndRecoversOnRetry`).
- **Deployment signing secret guard:** IMPLEMENTED (`WebhookController` `payonce.webhook.require-explicit-secret:false` default-disabled; mandatory deployment enforcement & startup test outstanding).
- **Outstanding:** Actual process-kill crash scenarios (deferred to benchmark phase), independent SQLite ledger & signed webhook cross-check for the 4 latest runtime scenarios.

## Phase 4B.5 Acceptance Update (2026-12-10)
- **DEF-070..DEF-073:** FIXED & VERIFIED (SQLite V1->V2 migration `user_version = 2`, `processor_ref` persisted and returned, `refund_op_` operationId transmitted).
- **DEF-074..DEF-077 (Escalated refund recovery & 30s scheduling):** FIXED & VERIFIED (`RefundWorker.recoverEscalatedRefunds` + `recoverSingleEscalatedRefund` with `next_retry_at` due-time check, `IDEMPOTENT_REFUND` gated `HTTP_404` replay, `validateEvidence`, and 30s backoff).
- **DEF-078..DEF-082 (Stale port 8080 backend & fencing growth):** RESOLVED (stopped stale `PID 23160`, started updated backend, recovered `3a90bc5a-8b2a-4db3-9e9d-57e2c59f5bb9` to `SUCCEEDED` / `COMPLETED`).
- **Historical discrepancy:** `b60d2c64-4b5b-4aa6-bed0-37075bd15a80` retains `refund_op_b60d2c64...` in PostgreSQL vs `b60d2c64...` in SQLite (pre-4B.3 legacy contract); preserved without overwriting.

## Phase 4 Completion Update (2026-12-11)
- **V11 (`V11__reconciliation_findings_and_accounting.sql`):** Added `financial_reconciliation_findings` (with deduplicated active-finding unique index `idx_findings_active_unique`) and `order_financial_summaries`.
- **Durable Findings & Automatic Payment Recovery (`FinancialReconciliationWorker`):** Recovers `PROCESSOR_SUCCESS_LOCAL_UNRESOLVED` payments via `TransitionEngine.applyPaymentObservation(..., ObservationSource.RECONCILIATION, ...)`, resolves findings when `CONSISTENT`, and persists deduplicated findings for unresolved discrepancies.
- **Order-Level Accounting (`OrderFinancialAccountingService`):** Computes integer-paise `expected_amount_paise`, `distinct_collections_count`, `gross_collected_paise`, `successful_refunds_count`, `refunded_paise`, `net_collected_paise`, and `classification` (`CONSISTENT`, `REFUND_OUTSTANDING`, `OVERCOLLECTED`, `UNDERCOLLECTED`, `EVIDENCE_INCOMPLETE`).
- **Processor Ledger Discovery (`mock-processor/app.py`):** Added `/internal/ledger/payments` and `/internal/ledger/refunds` with bounded pagination (`limit <= 100`, integer `cursor >= 0`).
- **Acceptance Script (`scripts/verify-phase4.ps1`):** Added PowerShell 5.1 one-command acceptance gate.

## Phase 4 Final Acceptance Update (2026-12-11)
- **DEF-089..DEF-095:** FIXED & VERIFIED (`V12__remediate_historical_severity_and_claims.sql`, `FinancialReconciliationWorker` severity upsert + `TransitionEngine.ObservationResult` inspection + `discoverUnknownProcessorTransactions()`, `OrderFinancialAccountingService` per-entity positive evidence `verifiedChecks >= relevantEntities`, `X-Internal-Token` auth on `/internal/ledger/*`).
- **Automated Suites:** Java `50/50` passed (`payonce_test`), Python `10/10` passed, Frontend `vite build` passed.
