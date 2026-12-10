# 03 — Elaboration: Glossary, Failure Modes, Use Cases & State Machines

> **Status:** Architecture Approved (Gate 3 conceptual understanding assessment pending student review)

---

## 3.1 Glossary
- **Order:** A customer's purchase at a stall, with integer `amount_paise` (INR 20–2,000), 15-minute checkout expiry, and lifecycle status.
- **Payment Attempt:** One request to the processor to collect the full order amount. An order may have multiple attempts over time, but **at most one unresolved (`PENDING`) attempt** at any instant.
- **Idempotency Key:** A client-generated unique key per logical operation (e.g., per order intent), sent with every retry.
- **Unknown Outcome:** The client or server cannot determine whether a processor request succeeded or failed (e.g., network timeout).
- **Force Sync / Status Poll:** Querying the processor for the current status of a known `payment_id`.
- **Webhook:** An asynchronous HTTP callback from the processor reporting a status change. May be delayed, duplicated, or out of order.
- **Duplicate Charge:** Two or more successful payments collected for one order.
- **Reconciliation:** A periodic job (every 30s) that scans unresolved/mismatched orders and resolves or escalates them (at 60m).
- **Atomic Transition:** A state change executed inside a DB transaction using `SELECT ... FOR UPDATE` (or conditional `UPDATE`) so concurrent writers cannot interleave.

---

## 3.2 Core Failure Modes (F1–F9)

| ID | Failure | Naive Behavior | PayOnce Design |
| :--- | :--- | :--- | :--- |
| **F1** | Request sent, reply lost | Customer retries, creates 2nd payment | Poll the same `payment_id`; never create a new attempt while `PENDING` |
| **F2** | Request never reached server | Retry creates duplicate order | `idempotency_key` `UNIQUE` constraint returns existing order |
| **F3** | Processor delays reply past timeout | Client shows "Failed" | Client shows `"Checking your payment. Please do not pay again."` & polls with backoff |
| **F4** | Webhook arrives before poll result | Two writers mark `PAID` | Central Transition Engine with `SELECT ... FOR UPDATE`; 2nd writer no-ops |
| **F5** | Webhook duplicated | Double side effects | Idempotent webhook handler keyed by `event_id` (`UNIQUE`) |
| **F6** | Double-tap within milliseconds | Two payment attempts | UI disables Pay button; DB partial unique index enforces 1 active attempt |
| **F7** | Server crash between DB write & processor call | Orphaned payment / lost order | Transactional Outbox: attempt + outbox task saved in one DB transaction |
| **F8** | Processor says success for already `PAID` order | Double money kept | Auto-refund duplicate amount via durable refund task; order stays `PAID` |
| **F9** | Clock skew between systems | Wrong expiry decisions | Server-controlled UTC timestamps only |

---

## 3.3 Use Cases (UC1–UC9)
- **UC1:** Happy path — customer creates order and pays successfully on first attempt.
- **UC2:** Timeout then poll — network drops reply; client polls backend; backend force-syncs; order becomes `PAID`.
- **UC3:** Definitive failure & retry — processor confirms terminal failure; order becomes `FAILED`; customer retries with **same `order_id`** and **new `payment_id`**.
- **UC4:** Double-tap — customer taps Pay 3x in 500 ms; DB partial unique index + lock returns `409 Conflict` with existing `PENDING` attempt.
- **UC5:** Webhook & poll race — both report success simultaneously; `SELECT ... FOR UPDATE` serializes them; winner transitions to `PAID`, loser no-ops.
- **UC6:** Duplicate success & auto-refund — second success arrives for a `PAID` order; system creates durable refund task for the duplicate amount; order stays `PAID`.
- **UC7:** Server crash & recovery — server crashes after DB commit before processor call; outbox worker / 30s reconciliation resumes it.
- **UC8:** Fraud hold — pre-submission fraud scorer flags suspicious pattern; order moves to `HELD` for authorized review (not auto-blocked).
- **UC9:** Admin review — authorized admin releases (`HELD -> PENDING`) or cancels (`HELD -> FAILED`) a held order.

---

## 3.4 State Machines

### A. Order State Machine
| From | Trigger | Guard Condition | To | Side Effect | Lock / SQL |
| :--- | :--- | :--- | :--- | :--- | :--- |
| *(none)* | Create order | Valid amount (2000–200000 paise), unique `idempotency_key` | `CREATED` | Insert order | `UNIQUE(idempotency_key)` |
| `CREATED` / `FAILED` | Submit payment | No active `PENDING` attempt; not expired; fraud=ALLOW | `PENDING` | Insert `PaymentAttempt` + Outbox task | `SELECT ... FOR UPDATE` on `orders` |
| `CREATED` / `FAILED` | Submit payment | Fraud=HOLD | `HELD` | Log fraud snapshot & alert | `SELECT ... FOR UPDATE` |
| `HELD` | Admin release | Authorized admin | `PENDING` | Create Outbox task | `SELECT ... FOR UPDATE` |
| `HELD` | Admin cancel | Authorized admin | `FAILED` | Audit log | `SELECT ... FOR UPDATE` |
| `PENDING` | Processor success | First writer | `PAID` | Audit log, metrics | `SELECT ... FOR UPDATE` |
| `PENDING` | Processor failure | Definitive terminal failure | `FAILED` | Audit log (retry now allowed) | `SELECT ... FOR UPDATE` |
| `CREATED` | 15m expiry | No attempt submitted | `EXPIRED` | Audit log | `SELECT ... FOR UPDATE` |
| `PENDING` | 15m expiry | Outcome still unknown | `NEEDS_RECONCILIATION` | Continue 30s scan; escalate at 60m | `SELECT ... FOR UPDATE` |
| `NEEDS_RECONCILIATION` | Recon / Webhook | Outcome confirmed | `PAID` \| `FAILED` | Audit log | `SELECT ... FOR UPDATE` |
| `PAID` | 2nd success | Duplicate `payment_id` succeeded | `PAID` | Create durable `Refund` task; alert | `SELECT ... FOR UPDATE` |

### B. PaymentAttempt State Machine
`INITIATED` -> `PENDING` -> `SUCCEEDED` | `FAILED` | `UNKNOWN` (on timeout/crash, resolved via `force_sync` or webhook).

### C. Refund State Machine
`REQUESTED` -> `PROCESSING` -> `SUCCEEDED` | `FAILED` (retried with exponential backoff; unknown refund outcomes are investigated via status check before retrying).

---

## 3.5 Extended Failure Modes (F10–F20)
- **F10 (Outbox worker crash mid-lease):** Worker crashes after claiming an outbox task -> `locked_until` expires; recovering worker checks `force_sync` before re-submitting.
- **F11 (Out-of-order webhooks):** `FAILED` or `PENDING` webhook arrives after `SUCCEEDED` -> Transition Engine rejects backward transition.
- **F12 (Idempotency key reused with different payload):** Client bug sends same `Idempotency-Key` with different `amount_paise` or `stall_id` -> rejected with `422 Unprocessable Entity`.
- **F13 (Checkout abandoned before payment):** Order stays `CREATED` past 15m -> transitions to `EXPIRED`.
- **F14 (Payment unresolved past 15m):** Order stays `PENDING` past 15m -> transitions to `NEEDS_RECONCILIATION` (never auto-failed).
- **F15 (Refund timeout / unknown refund outcome):** Processor times out on refund -> `Refund` stays `PROCESSING`/`UNKNOWN`; worker verifies refund status before retrying.
- **F16 (Invalid or replayed webhook):** Bad HMAC signature or stale timestamp -> rejected with `401` and zero state change.
- **F17 (Processor temporary 503):** Mock/Hyperswitch unavailable -> attempt stays `PENDING`; backoff poller + outbox retry.
- **F18 (Rate-limit / burst abuse):** Excessive order creation per stall/payer -> Redis rate limiter returns `429`.
- **F19 (Fraud false positive):** Legitimate customer flagged -> `HELD` for admin review rather than hard-blocked.
- **F20 (Stale UI state on page refresh):** Customer refreshes browser -> recovers `order_id` and `Idempotency-Key` from storage and polls `GET /v1/orders/{id}`.

## 3.6 System Invariants (INV-01–INV-15)
1. **INV-01:** An order is never both `PAID` and `FAILED`.
2. **INV-02:** An order transitions to `PAID` at most once.
3. **INV-03:** Net successful collections (`SUCCEEDED` payments minus `SUCCEEDED` refunds) per order is at most `1`.
4. **INV-04:** At most one `PaymentAttempt` per order may be in an unresolved state (`INITIATED`, `PENDING`, `UNKNOWN`) at any time.
5. **INV-05:** `(stall_id, idempotency_key)` uniquely identifies an order intent; payload mismatch returns `422`.
6. **INV-06:** All monetary amounts are integer paise (`2000 <= amount_paise <= 200000`).
7. **INV-07:** No partial or split payments; every attempt equals `orders.amount_paise`.
8. **INV-08:** Database row locks (`SELECT ... FOR UPDATE`) are never held during external HTTP calls.
9. **INV-09:** Every `PaymentAttempt` and its `outbox_tasks` row are committed in the same DB transaction.
10. **INV-10:** Webhook processing is idempotent per `(provider, event_id)`.
11. **INV-11:** Every state transition is executed by the central Transition Engine and recorded in `transition_logs`.
12. **INV-12:** Unresolved `PENDING` orders past 15m move to `NEEDS_RECONCILIATION`, never `FAILED`.
13. **INV-13:** A new payment attempt is permitted only when the order is `CREATED` or `FAILED` (after definitive terminal failure) and not expired.
14. **INV-14:** All timestamps are server-controlled UTC (`TIMESTAMPTZ`).
15. **INV-15:** No real PII, VPAs, or secrets are stored or logged.
