# PayOnce — Phase 11 Acceptance Report

**Branch:** `feature/phase11-hyperswitch-reliability-lab`  
**Baseline:** `93c4ada` (`feat: implement Phase 10 advisory ML risk intelligence and merchant analytics (#4)`)

## 1. Hyperswitch Sandbox Integration
- **Status:** `IMPLEMENTED AND CONTRACT-TESTED` (`PENDING_OWNER` for live external sandbox credentials; INR 0 free sandbox only).
- **Adapter & Routing:** `HyperswitchPaymentProcessorAdapter.java` + `PaymentProcessorRegistry.java` (`MOCK` `@Primary` default, immutable per attempt, no unsafe automatic fallback).
- **Contract Tests:** `HyperswitchAdapterContractTest` (**4/4 passed**, `BUILD SUCCESS`).

## 2. Interactive Payment Reliability Lab
- **Scenarios:** `NORMAL_PAYMENT`, `DROP_RECOVERY`, `SETTLE_SUCCESS`, `SETTLE_FAILURE`, `IDEMPOTENT_RETRY` (3 repeated `initiateAttempt` calls with same idempotency key, verifying `persistedAttempts == 1` and `succeeded == 1`).
- **Architectural Safeguards:**
  - Removed fabricated `TransitionEngine.applyPaymentObservation` webhook shortcut and fake 2nd attempt from `ReliabilityLabController.java`.
  - Duplicate-collection & corrective-refund (`10/10` corrective refunds) remains an owner-operated CLI benchmark (`simulation/experiments/e6_phase4_benchmark.py`) so `PaymentAttemptService` active-attempt/order-state guards are never weakened.
  - Added 60-second bounded `TIMED_OUT` deadline and strict `succCount == 1` verdict checks.
- **Integration Test:** `Phase11ReliabilityLabIntegrationTest` (**1/1 passed**, `BUILD SUCCESS`).
- **Playwright:** **11/11 passed (`1.3m`)** (`npx playwright test --workers=1`).
