# Phase 8 Known Limitations

1. **Unresolved Reconciliation Findings**: At the last audit, PostgreSQL `financial_reconciliation_findings` contained `153` `OPEN` findings (`123` `PROCESSOR_NOT_FOUND_REVIEW`, `14` `UNKNOWN_PROCESSOR_PAYMENT`, `8` `UNKNOWN_PROCESSOR_REFUND`, `6` `PROCESSOR_UNAVAILABLE`, `2` `OPERATION_ID_MISMATCH`) and `14` `RESOLVED` findings (`0` duplicates). Full historical provenance per finding was not traced.
2. **Automated Tracing Parenting Assertions**: Live Java `CLIENT` -> Python `SERVER` tracing was verified in Tempo (`9ff5f021dbaf7462116838f18134a890`), but an automated unit/integration test asserting `Python SERVER parentSpanId == Java CLIENT spanId` in-memory is not yet implemented.
3. **DROP Recovery Metric Accuracy**: `EXP-02` reached `PAID`, but `payonce_payments_outcomes_total` remained unchanged (`63->63`) during the experiment run.
4. **Expired Checkout Authorization Recovery UX**: Dedicated recovery state in `CheckoutPage.tsx` after checkout token expiration and its Playwright test are pending.
5. **Intermediate Alert `pending` State**: `PayOnceBackendDown` `FIRING -> INACTIVE` was captured (`docs/evidence/phase8/exp09-recovered.json`), while the intermediate `pending` state was not captured.
6. **Acceptance Gate Coverage**: `scripts/verify-phase8.ps1` runs Java, Python, Frontend build, Playwright E2E, live health checks, and `run-phase8-experiments.ps1`, but does not yet enforce `EXP-05`, `EXP-06`, `EXP-08`, `EXP-14`, or Grafana screenshot checks in a single gate.
