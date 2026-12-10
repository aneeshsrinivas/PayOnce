# PayOnce Defect Register

| ID | Component | Description | Severity | Status | Fix / Evidence |
| :--- | :--- | :--- | :--- | :--- | :--- |
| **DEF-01** | `frontend/src/App.tsx` | `Pay Now (Sandbox)` button remained visible/clickable after `PAID`, creating a new order on click. | High | **Fixed** | Removed Pay button when `orderStatus === 'PAID'`; added explicit `New Checkout` button (`data-testid="new-checkout-button"`). |
| **DEF-02** | `frontend/src/App.tsx` | Page refresh (`Ctrl+R`) or tab reopen lost `orderId` and `orderStatus`. | High | **Fixed** | Persisted `payonce_active_checkout` in `localStorage` and recovered `GET /v1/orders/{orderId}` on mount. |
| **DEF-03** | `frontend/src/App.tsx` | Rapid double-click could fire two `createAndPay` calls before React state updated. | Medium | **Fixed** | Added synchronous `inFlightRef` guard in `createAndPay`. |
| **DEF-04** | `mock-processor/app.py` | `/tmp/mock_ledger.json` was ephemeral on container recreation and lacked transactional locking. | Medium | **Fixed** | Replaced with SQLite (`/data/mock_ledger.db`) on persistent Docker volume `mockdata`. |
