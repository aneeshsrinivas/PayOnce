# Phase 8 Observability Completion Checklist

| ID | Requirement | Evidence / Implementation | Status |
|---|---|---|---|
| EXP-01 | Normal successful payment | `scripts/run-phase8-experiments.ps1` (`orderId=2708ec21-f014-4205-ae38-e21307ea2618`, `PAID`, `metric=62->63`) | PASS |
| EXP-02 | DROP response-loss recovery | `scripts/run-phase8-experiments.ps1` (`orderId=c0df6f31-16d7-4d9f-a5c1-1273b368a19d`, `PAID`, `metric=63->63`) | PASS |
| EXP-03 | SETTLE_SUCCESS | `scripts/run-phase8-experiments.ps1` (`orderId=7ef6702a-3426-42f5-ae31-f2f8a6a15fdf`, `PAID`) | PASS |
| EXP-04 | SETTLE_FAILURE | `scripts/run-phase8-experiments.ps1` (`orderId=e701e6ab-2674-4d2e-8eb7-5448461e7591`, `FAILED`) | PASS |
| EXP-05 | Duplicate collection & corrective refund | `simulation/experiments/e6_phase4_benchmark.py` (`runId=e6-1797488853`, `20` orders, `10/10` refunds) | PASS |
| EXP-06 | Refund response-loss recovery | `simulation/experiments/e6_phase4_benchmark.py` (`refundId=be2730b8-1970-4fa2-a741-2c12bccbcef3`, `SUCCEEDED`, `2.661s`) | PASS |
| EXP-07 | Rate limiting | `scripts/run-phase8-experiments.ps1` (`got429=True`, `metric=3->4`) | PASS |
| EXP-08 | Telemetry outage tolerance | `scripts/run-phase8-ops-experiments.ps1` (`orderId=bcdadc2e-e458-4110-b883-2aacd170993b`, `PAID`, PG+SQLite 1:1) | PASS |
| EXP-09 | Alert firing and recovery | `docs/evidence/phase8/exp09-recovered.json` (`PayOnceBackendDown` `FIRING` -> `INACTIVE`; intermediate `pending` not captured) | PASS |
| EXP-10 | Concurrent payment tabs | `frontend/tests/phase8-concurrency.spec.ts` (`9.8s`) | PASS |
| EXP-11 | Stale checkout identity | `frontend/tests/phase8-concurrency.spec.ts` (`10.8s`) | PASS |
| EXP-12 | Concurrent New Checkout & Pay Now | `frontend/tests/phase8-concurrency.spec.ts` (`10.4s`) | PASS |
| EXP-13 | Legacy unresolved checkout migration | `frontend/tests/phase8-concurrency.spec.ts` (`2.0s`) | PASS |
| EXP-14 | Snapshot failure & recovery | `Phase8ObservabilityIntegrationTest.snapshotFailurePreservesLastValidGaugesAndRecovers` (`5/5` passed) | PASS |
| TRACE | Genuine Java CLIENT -> Python SERVER trace | Tempo `9ff5f021dbaf7462116838f18134a890` (`payonce-backend` CLIENT -> `payonce-mock-processor` SERVER) | PASS |
| GRAFANA | Four dashboards verified with real data | Verified in Chrome (`Overview`, `Payment Reliability`, `Workers & Refunds`, `Financial Reconciliation`) | PASS |
