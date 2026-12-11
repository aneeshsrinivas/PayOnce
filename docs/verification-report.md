# PayOnce Independent Functional Verification Report

> **Honesty Policy:** Browser E2E tests are marked `NOT TESTED` until executed in a live browser/Playwright runner. Historical `E6` ([e6_refunds.json](file:///c:/Users/anees/OneDrive/Desktop/PayONCE/results/e6_refunds.json)) is classified as a **mock-processor refund smoke test**; full PayOnce end-to-end automatic refund verification remains pending.

| Test Case | Expected Behavior | Status | Evidence / Notes |
| :--- | :--- | :--- | :--- |
| **Backend: Order & Attempt Reliability** | Min/max amounts, 3x replay, 8-thread concurrent creation, `HOLD` persistence, expiry, `422` conflict. | **PASS** | `OrderReliabilityIntegrationTest` + `PaymentAttemptPatch01IntegrationTest` (`payonce_test`). |
| **Backend: Reconciliation & Refunds** | 15m `NEEDS_RECONCILIATION`, 60m alert deduplication, idempotent refund creation. | **PASS** | `ReconciliationAndRefundIntegrationTest` (`payonce_test`). |
| **Browser E2E (Cases 1–10)** | Normal pay, post-PAID block, double-click, refresh recovery, `NEEDS_RECONCILIATION` polling, outage recovery. | **NOT TESTED** | Code fixed in `App.tsx` (`npm run build` passed), but automated Playwright browser suite not yet executed. |
| **11. Merchant interface** | Merchant dashboard with orders, pending >30s warning, alerts. | **NOT IMPLEMENTED** | Deferred to next milestone. |

## Phase 4A Checkpoint Verification (2026-12-10)
- **Automated Suites:** Java `26/26` passed (`payonce_test` with `current_database()` guard before `TRUNCATE ... CASCADE`); Python `4/4` passed; Frontend `npm run build` passed.
- **New Regression Tests (`Phase4AEvidenceAndFencingIntegrationTest`):**
  - `atomicEscalationCreatesOneAlert`
  - `staleWorkerCannotSetSubmissionMarkerAfterOwnershipLoss`
  - `duplicateRefundObligationRecoveredAndIdempotent`
  - `transitionEngineValidatesProviderOpRefAmountAndOldAttempts`
  - `pollingFencingTokenPreventsStaleScheduleOverwrite`
  - `webhookRejectsMissingProviderAndInvalidUuid`
  - `escalationRollsBackWhenAlertInsertFailsAndRecoversOnRetry`
  - `webhookRollsBackOnFailureAndRecoversOnRetry`
- **Live Runtime Scenarios (PostgreSQL `payonce`, V8 applied):**
  - `SUCCESS`: Order `92769f73-5f03-47d5-be88-d202cc8b467d` / Attempt `6a0c4613-0289-49f8-8dc4-f28f38d015f7` -> `PAID` / `SUCCEEDED`, `COMPLETED`
  - `SETTLE_SUCCESS`: Order `fc7b21d9-6b75-4b53-b876-66431c7d95b2` / Attempt `6c5772bf-f9db-491e-8acc-eeb93af374ea` -> `PAID` / `SUCCEEDED`, `COMPLETED`
  - `SETTLE_FAILURE`: Order `fa235e5f-78f5-43ec-b87d-cb8d38640864` / Attempt `1495958a-6862-4145-a492-a0355217804a` -> `FAILED` / `FAILED`, `COMPLETED`
  - `DROP`: Order `ebd0ba29-4cd6-476c-8738-dedbce72e9cd` / Attempt `96d3c148-8481-46b6-99b6-8dc55774f3b3` -> `PAID` / `SUCCEEDED`, `COMPLETED`
- **Outstanding:** Independent SQLite ledger & signed webhook cross-check for the 4 latest runtime scenarios; deployment secret startup test; process-kill crash scenarios.

## Phase 4B.5 Acceptance Verification (2026-12-10)
- **Automated Suites:** Java `36/36` passed (`payonce_test`); Python `6/6` passed; Frontend `npm run build` passed.
- **Historical Refund (`b60d2c64-4b5b-4aa6-bed0-37075bd15a80`):** PostgreSQL `SUCCEEDED`, SQLite `SUCCEEDED`, Outbox `COMPLETED`, `fencing_token = 11`, Net = `10000` paise.
- **Second Refund (`3a90bc5a-8b2a-4db3-9e9d-57e2c59f5bb9`):** Recovered by `RefundWorker` to PostgreSQL `SUCCEEDED`, SQLite `SUCCEEDED`, Outbox `COMPLETED`, `fencing_token = 723`, matching `refundOperationId = refund_op_3a90bc5a-8b2a-4db3-9e9d-57e2c59f5bb9` and `processorRef = ref_refund_3a90bc5a-8b2a-4db3-9e9d-57e2c59f5bb9`, Net = `10000` paise.

## Phase 4 Final Verification (2026-12-11)
- **Automated Suites:** Java `44/44` passed (`payonce_test`, V11 applied); Python `10/10` passed (including `test_ledger_pagination_and_invalid_cursor`); Frontend `npm run build` passed.
- **Historical Refunds Preserved:** `b60d2c64-4b5b-4aa6-bed0-37075bd15a80` and `3a90bc5a-8b2a-4db3-9e9d-57e2c59f5bb9` remain `SUCCEEDED` / `COMPLETED`.
- **Outstanding (Deferred to Phase 5 / Benchmarks):** Full E6 multi-order benchmark run, cross-process `DROP` refund live run, and `verify-phase4.ps1` end-to-end execution.

## Phase 4 Final Verification Update (2026-12-11)
- **Full Acceptance Script (`.\scripts\verify-phase4.ps1`):** Exit code `0` (`50/50` Java, `10/10` Python, Frontend build, Flyway `V11`, `0` false-`CONSISTENT` orders, `X-Internal-Token` `401`/`200`).
- **Live Duplicate & Automatic Refund (`2cf5f152-8384-4ab3-b704-bfa8755ece89`):** `20000` paise gross, `10000` paise refunded (`18f37ee0-70c9-4028-9e3b-98b3d8462775`), `10000` paise net, `0` accepted-payment refunds.
