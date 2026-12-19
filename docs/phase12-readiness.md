# PayOnce — Phase 12 Readiness & Frontend Inventory (INR 0 Budget)

## 1. Phase 11 Local Closure Status
- **Local Acceptance Gate (`.\scripts\verify-phase11.ps1`):** `PHASE11_ACCEPTANCE_RESULT=PASS` (exit code `0`, `results/phase11-acceptance-gate.json`).
- **External Hyperswitch Status:** `PENDING_OWNER / AWAITING_SANDBOX_INVITATION` (Juspay invite-only sandbox; `PAYONCE_HYPERSWITCH_ENABLED=false` by default, `HyperswitchAdapterContractTest` 4/4 passing).

## 2. Frontend Readiness Inventory
| Page / Route | Existing Functionality & Data | Phase 12 Opportunities |
| --- | --- | --- |
| **Landing** (`/`) | Marketing hero, features, navigation | Polish responsive spacing & micro-interactions |
| **Login / Register** (`/login`, `/register`) | JWT auth, validation, rate-limit handling | Consistent form card styling |
| **Checkout** (`/demo`, `/checkout/:orderId`) | Scoped checkout token, simulation modes, Web Lock concurrency, expired auth recovery | Modernize receipt & status timeline |
| **Merchant Overview** (`/dashboard`) | `GET /v1/merchant/overview` KPIs | Add revenue/volume trend charts & Risk summary card |
| **Orders** (`/dashboard/orders`) | Paginated orders table | Add advanced filters, search, & checkout link action |
| **Transactions** (`/dashboard/transactions`) | Payment attempts list | Add payment lifecycle explorer drawer |
| **Refunds** (`/dashboard/refunds`) | Corrective & merchant refunds list | Add refund analytics & gross/refunded/net breakdown |
| **Reconciliation** (`/dashboard/reconciliation`) | Open discrepancy findings table | Add full reconciliation history & consistency rate chart |
| **Risk Intelligence** (`/dashboard/risk`) | 6 KPIs, bar chart, filters, `Inspect` modal | Add time-series risk trend chart |
| **Reliability Lab** (`/dashboard/reliability-lab`) | 5 interactive scenarios + timeline + invariants | Add run history table & copyable IDs |
| **Developers** (`/dashboard/developers`) | API key creation, one-time display, revocation | Add interactive API reference & cURL/PowerShell snippets |
| **Settings** (`/dashboard/settings`) | Account settings | Add theme/preferences & webhook config view |

## 3. Phase 12 Implementation Scope (INR 0)
- Shared design system & responsive dashboard shell.
- Merchant-scoped financial charts, risk trend chart, and reconciliation history.
- Payment lifecycle explorer & Developer API documentation.
- Zero-cost public deployment documentation (e.g., free-tier static/container options without paid plans).
