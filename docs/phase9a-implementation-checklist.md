# PayOnce — Phase 9A Implementation Checklist

Branch: `feature/phase9-deployment-readiness`  
Baseline Commit: `d4568af` (`feat: integrate Phase 8 observability and operational reliability`)  
Gate: `scripts/verify-phase9a.ps1` (also reached through `scripts/verify-phase8.ps1`)  
Result artifact: `results/phase9a-acceptance-gate.json`

| ID | Requirement | Status | Verification Evidence |
| --- | --- | --- | --- |
| P9A-01 | Fix Python test discovery | PASS | Current source run inside `payonce-mock-processor`: `Ran 13 tests ... OK`, exit `0`; the gate requires at least 13 tests and no skips. |
| P9A-02 | Automated Java `CLIENT` span + W3C `traceparent` parenting regression test | PASS | `Phase8ObservabilityIntegrationTest.clientSpanIsCreatedAndInjectedAsTraceparentParent` now asserts tracer/propagator presence instead of silently returning; `Phase8ObservabilityIntegrationTest` passed `7/7` in isolation and the full gate ran `70/70`. |
| P9A-03 | DROP recovery metric correctness (`EXP-02` outcome counter) | PASS | `EXP-02` reached `PAID` and `payonce_payments_outcomes_total` increased `16 -> 17`; gate requires both conditions. |
| P9A-04 | Reconciliation findings investigation and documentation | PASS | Historical `153 OPEN / 14 RESOLVED` rows preserved; no historical row resolved or deleted. Current audit totals `159 OPEN / 14 RESOLVED`, including audit-created `PROCESSOR_UNAVAILABLE` findings for old PAID orders. Documented in `docs/phase8-known-limitations.md` and `docs/phase9a-acceptance-report.md`. |
| P9A-05 | Expired checkout authorization recovery UX | PASS | `CheckoutPage.tsx` renders an explicit expired-authorization recovery state; `frontend/tests/phase9a-auth-recovery.spec.ts` is included in the `9/9` passing Playwright run. |
| P9A-06 | Acceptance gate correctness | PASS | Gate enforces mandatory check IDs, tri-state `PASS`/`FAIL`/`NOT TESTED`, readiness before live tests, bounded timeouts, missing/failed mandatory rejection, and historical/current separation. `-SelfTest` passed all four control cases, including controlled failed and missing mandatory checks. |
| P9A-07 | Security and evidence review | PASS | No real credentials or private keys found; only development placeholder defaults are tracked (`.env.example`, `application.yml`, `SecurityConfig.java`, `MockPaymentProcessorAdapter.java`, `WebhookController.java`, `prometheus.yml`, `docker-compose.yml`, `mock-processor/app.py`). Raw Phase 8 evidence is absent from the working tree and remains in `stash@{0}`; it was not sanitized. |
| P9A-08 | Phase 9A checklist and acceptance report | PASS | `docs/phase9a-implementation-checklist.md` and `docs/phase9a-acceptance-report.md` updated with current results, isolated live reconciliation evidence, defects fixed, limitations, and owner commands. |

## Mandatory Gate Checks

`java-tests`, `python-tests`, `frontend-build`, `compose-config`,
`prometheus-config`, `prometheus-rules`, `postgres-readiness`, `redis-readiness`,
`mock-processor-readiness`, `backend-readiness`, `prometheus-readiness`,
`tempo-readiness`, `grafana-readiness`, `frontend-readiness`,
`backend-runtime-freshness`, `mock-processor-runtime-freshness`, `playwright-e2e`,
and `phase8-live-experiments`.

A failed, missing, or `NOT TESTED` mandatory check forces the overall gate result to
`FAIL`. Live tests are only attempted after all readiness checks pass.

## Final Counts

- Java: `70` run, `0` failures, `0` errors, `0` skipped.
- Python: `13` run, `OK`.
- Playwright: `9` passed, `0` failed, `0` skipped.
- Live experiments: `7` total, `7` passed, `0` failed.
- Prometheus rules: `5`.
- Isolated normal payment summary: `CONSISTENT` (`10000 / 10000 / 10000` paise).
- Isolated refund summary: `CONSISTENT` (`25000` gross / `12500` refunded / `12500` net).

## Historical / Not Re-executed

- `EXP-05`, `EXP-06`, `EXP-08`, full `EXP-09` alert lifecycle, and Grafana
  screenshots are historical evidence only (`NOT TESTED` by this gate).
- Raw Phase 8 evidence is intentionally absent (stash), not sanitized.
- The 159 current `OPEN` findings are left for owner review; no historical finding
  was resolved or deleted.
