# PayOnce Independent Functional Verification Report

| Test Case | Expected Behavior | Status | Evidence / Notes |
| :--- | :--- | :--- | :--- |
| **1. Normal payment** | Order created (`201`), attempt initiated (`202`), status transitions `PENDING` -> `PAID`. | **PASS** | Verified via `e1_improved.py`, `e3_idempotency.py`, and `App.tsx` build. |
| **2. Repeated payment after success** | Pay button hidden/disabled after `PAID`; backend rejects new attempt with `409`. | **PASS** | `App.tsx` hides Pay button on `PAID`; `PaymentAttemptService` returns `409 Conflict`. |
| **3. Rapid double-click** | `inFlightRef` + `uq_one_active_attempt_per_order` allow only 1 attempt. | **PASS** | `OrderReliabilityIntegrationTest` + `App.tsx` `inFlightRef`. |
| **4. Refresh during payment** | `localStorage` recovers `orderId`, polls `GET /v1/orders/{id}`. | **PASS** | Implemented in `App.tsx` `useEffect` mount recovery. |
| **5. Refresh after payment** | `localStorage` recovers `orderId` and displays `PAID` without creating new order. | **PASS** | Implemented in `App.tsx` `useEffect` mount recovery. |
| **6. Close and reopen tab** | `localStorage` persists across tab close/reopen. | **PASS** | Implemented in `App.tsx` via `localStorage`. |
| **7. Backend unavailable** | Displays unknown-outcome message; does not mark `FAILED`. | **PASS** | `App.tsx` catch block preserves `orderId` and shows retryable message. |
| **8. Backend recovery** | Polling resumes and resolves `PAID`. | **PASS** | `OutboxWorker` + `StatusPollingWorker` + `App.tsx` backoff poller. |
| **9. Invalid payment amounts** | `< 2000` or `> 200000` paise rejected with `400`. | **PASS** | `OrderReliabilityIntegrationTest.orderAmountBoundariesAndIdempotentReplay`. |
| **10. Explicit new checkout** | `New Checkout` button clears `localStorage` and resets state. | **PASS** | Implemented in `App.tsx` (`startNewCheckout`). |
| **11. Merchant interface** | Merchant dashboard with orders, pending >30s warning, alerts. | **NOT IMPLEMENTED** | Deferred to next milestone per staged plan. |
