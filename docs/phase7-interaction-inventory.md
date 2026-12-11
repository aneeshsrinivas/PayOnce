# PayOnce Phase 7 Interactive Element Inventory

| ID | Route | Role | Control | Expected Behaviour | Result |
|---|---|---|---|---|---|
| INT-01 | `/` | Public | `Try sandbox checkout` link | Navigates to `/demo` | PASS |
| INT-02 | `/` | Public | `Simulate lost response` button | Toggles uncertain-response recovery explanation | PASS |
| INT-03 | `/` | Public | `Replay duplicate detection` button | Toggles ₹100+₹100-₹100=₹100 visual | PASS |
| INT-04 | `/contact` | Public | `Send message` button | Validates & posts `POST /v1/contact` | PASS |
| INT-05 | `/register` | Merchant | `Create account` button | Registers merchant via `POST /v1/auth/register` | PASS |
| INT-06 | `/dashboard/orders` | Merchant | `Create order` button | Creates merchant-owned order via `POST /v1/orders` | PASS |
| INT-07 | `/dashboard/orders` | Merchant | `Copy link` button | Copies scoped checkout URL with `token` | PASS |
| INT-08 | `/dashboard/developers` | Merchant | `Create API key` button | Creates key & displays one-time secret | PASS |
| INT-09 | `/dashboard` | Merchant | `Logout` button | Calls `POST /v1/auth/logout` & redirects `/login` | PASS |
| INT-10 | `/demo` | Customer | `Pay Now` button | Initiates payment with `X-Checkout-Token` -> `PAID` | PASS |
