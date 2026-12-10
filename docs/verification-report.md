# PayOnce Independent Functional Verification Report

> **Honesty Policy:** Browser E2E tests are marked `NOT TESTED` until executed in a live browser/Playwright runner. Historical `E6` ([e6_refunds.json](file:///c:/Users/anees/OneDrive/Desktop/PayONCE/results/e6_refunds.json)) is classified as a **mock-processor refund smoke test**; full PayOnce end-to-end automatic refund verification remains pending.

| Test Case | Expected Behavior | Status | Evidence / Notes |
| :--- | :--- | :--- | :--- |
| **Backend: Order & Attempt Reliability** | Min/max amounts, 3x replay, 8-thread concurrent creation, `HOLD` persistence, expiry, `422` conflict. | **PASS** | `OrderReliabilityIntegrationTest` + `PaymentAttemptPatch01IntegrationTest` (`payonce_test`). |
| **Backend: Reconciliation & Refunds** | 15m `NEEDS_RECONCILIATION`, 60m alert deduplication, idempotent refund creation. | **PASS** | `ReconciliationAndRefundIntegrationTest` (`payonce_test`). |
| **Browser E2E (Cases 1–10)** | Normal pay, post-PAID block, double-click, refresh recovery, `NEEDS_RECONCILIATION` polling, outage recovery. | **NOT TESTED** | Code fixed in `App.tsx` (`npm run build` passed), but automated Playwright browser suite not yet executed. |
| **11. Merchant interface** | Merchant dashboard with orders, pending >30s warning, alerts. | **NOT IMPLEMENTED** | Deferred to next milestone. |
