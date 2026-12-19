# PayOnce — Phase 11 Implementation Checklist

**Branch:** `feature/phase11-hyperswitch-reliability-lab`  
**Baseline:** `93c4ada` (`feat: implement Phase 10 advisory ML risk intelligence and merchant analytics (#4)`)

| ID | Requirement | Status | Verification Evidence |
| --- | --- | --- | --- |
| P11-01 | Existing processor architecture audit | PASS | `PaymentProcessor.java` & `MockPaymentProcessorAdapter.java` inspected |
| P11-02 | Hyperswitch sandbox adapter | IN_PROGRESS | `HyperswitchPaymentProcessorAdapter.java` + `HyperswitchAdapterContractTest.java` |
| P11-03 | Explicit processor selection & immutable routing | IN_PROGRESS | `PaymentProcessorRegistry.java` (`MOCK` default, no unsafe fallback) |
| P11-04 | Payment & refund status normalization | IN_PROGRESS | Conservative mapping (`requires_capture` -> `PENDING`, never `SUCCEEDED`) |
| P11-05 | Secure webhook integration | PENDING | Constant-time HMAC verification |
| P11-06 | Idempotency & uncertain payment recovery | PENDING | Preserved in `TransitionEngine` & `OutboxWorker` |
| P11-07 | Interactive Payment Reliability Lab | PENDING | `/dashboard/reliability-lab` + `ReliabilityLabController` |
| P11-08..16 | Timeline, scenarios, observability, regression & docs | PENDING | `Phase11ReliabilityLabIntegrationTest` + Playwright |
