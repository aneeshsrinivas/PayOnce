# PayOnce Phases 5 & 6 Acceptance Report

## 1. Execution Summary
- **Baseline Commit:** `1d82c2066a5cf08ed94b62b44595e8c344ab3cd4`
- **Java Test Suite (`.\mvnw.cmd test`):** 63/63 passed, 0 failures, 0 errors, 0 skipped.
- **Python Mock Processor (`test_processor.py`):** 10/10 passed.
- **Frontend Production Build (`npm run build`):** `tsc && vite build` passed.
- **Live Infrastructure:** `payonce-postgres` (healthy, Flyway V14 applied), `payonce-redis` (`PONG`), `payonce-mock-processor` (port 8090), `payonce-backend` (port 8080 `/v1/health` and `/actuator/health` UP).

## 2. Acceptance Scenarios A–Z
| Scenario | Description | Status | Evidence |
|---|---|---|---|
| A, B | Merchant A & B register and login | PASS | `Phase5And6SecurityAndRateLimitIntegrationTest` |
| C, D | Merchant A creates order; Merchant B isolated (`404`) | PASS | `crossMerchantIsolationAndScopedCheckout` |
| E, F, G | Customer scoped checkout (`X-Checkout-Token`), order isolation, `PAID` | PASS | `crossMerchantIsolationAndScopedCheckout`, `App.tsx` |
| H, I, J, K, L | Idempotency, signed webhooks, corrective refunds, reconciliation | PASS | Existing 54+4 tests + V13/V14 safety gate |
| M, N | Expired, invalid signature, wrong issuer/audience, malformed JWT rejected (`401`) | PASS | `jwtValidationRejectsExpiredWrongIssuerAudienceTamperedAndMalformed` |
| O, P, Q | Refresh rotation, replay family revocation, logout revocation | PASS | `registrationLoginRefreshReplayLogoutAndRbac`, `concurrentRefreshLogoutAndDisabledAccount` |
| R | Merchant cannot access `/v1/admin/overview` (`403`) | PASS | `registrationLoginRefreshReplayLogoutAndRbac` |
| S, T, U, V | Login 429, 40-thread 2-instance Redis burst (10 admitted, 30 rejected), tenant isolation | PASS | `loginRateLimitReturns429AfterFiveAttempts`, `fortyConcurrentRequestsObeyTokenBucketAndIsolateTenants` |
| W, X | Redis failure policy (503 fail-closed on auth, fail-open on checkout/workers) | PASS | `RateLimitFilter.java` |
| Y, Z | Internal ledger endpoints require configured credential | PASS | `test_processor.py` + `MockPaymentProcessorAdapter` |
