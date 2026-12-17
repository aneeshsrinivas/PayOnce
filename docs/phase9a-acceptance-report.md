# PayOnce — Phase 9A Acceptance Report

**Branch:** `feature/phase9-deployment-readiness`  
**Baseline commit:** `d4568af` (`feat: integrate Phase 8 observability and operational reliability`)  
**Acceptance gate:** `scripts/verify-phase9a.ps1` (invoked through `scripts/verify-phase8.ps1`)  
**Machine-readable result:** `results/phase9a-acceptance-gate.json`

## Acceptance Result

The corrected acceptance gate reports **PASS** for all mandatory checks. Results are
tri-state (`PASS`, `FAIL`, `NOT TESTED`); a missing, failed, or `NOT TESTED`
mandatory check makes the overall result `FAIL`.

The gate's own controlled-rejection self-test was run before the acceptance run:

```text
SELF_TEST case=all-pass expected=PASS actual=PASS missing=[] failed=[] notTested=[] -> OK
SELF_TEST case=controlled-failed-mandatory expected=FAIL actual=FAIL missing=[] failed=[java-tests] notTested=[] -> OK
SELF_TEST case=controlled-missing-mandatory expected=FAIL actual=FAIL missing=[python-tests] failed=[] notTested=[python-tests] -> OK
SELF_TEST case=controlled-not-tested-mandatory expected=FAIL actual=FAIL missing=[] failed=[] notTested=[playwright-e2e] -> OK
SELF_TEST_RESULT=PASS
```

This demonstrates that the gate rejects both a failed mandatory check and a missing
mandatory check rather than treating incomplete evidence as acceptance.

## Current Executions (not historical evidence)

| Check | Result | Evidence |
| --- | --- | --- |
| Java tests (`mvnw.cmd test`) | PASS | `Tests run: 70, Failures: 0, Errors: 0, Skipped: 0`, exit `0` |
| Python tests (current source in `payonce-mock-processor`) | PASS | `Ran 13 tests ... OK`, exit `0` |
| Frontend build (`npm run build`) | PASS | `vite build` completed, exit `0` |
| Playwright (`npx playwright test --reporter=list`) | PASS | `9 passed`, `0 failed`, `0 skipped`, exit `0` |
| Docker Compose config | PASS | `docker compose config -q`, exit `0` |
| Prometheus config | PASS | `promtool check config`, `SUCCESS` |
| Prometheus rules | PASS | `promtool check rules`, `SUCCESS: 5 rules found` |
| PostgreSQL readiness | PASS | `pg_isready`: accepting connections |
| Redis readiness | PASS | `redis-cli ping`: `PONG` |
| Mock processor readiness | PASS | `/health` -> `UP` |
| Backend readiness | PASS | `/v1/health` -> `UP` |
| Prometheus readiness | PASS | `/-/healthy`; `payonce-backend` target `up=1` |
| Tempo readiness | PASS | `/ready` -> `ready` |
| Grafana readiness | PASS | `/api/health` -> `database=ok`, version `11.3.0` |
| Frontend readiness | PASS | `http://localhost:5173/` -> HTTP `200` |
| Backend runtime freshness | PASS | JAR newer than newest `backend/src/main` source; exactly one backend Java process |
| Mock-processor runtime freshness | PASS | Container and host `app.py`/`telemetry.py` MD5 hashes match |
| Live experiments | PASS | `LIVE_EXPERIMENTS_SUMMARY total=7 pass=7 fail=0` |

Live experiment details from the final standalone re-run:

- `EXP-01`: order reached `PAID`; `payonce_payments_outcomes_total` `15 -> 16`.
- `EXP-02`: DROP order reached `PAID`; outcome counter `16 -> 17` (the historical `63 -> 63` defect is not reproduced).
- `EXP-03`: `SETTLE_SUCCESS` reached `PAID`.
- `EXP-04`: `SETTLE_FAILURE` reached `FAILED`.
- `EXP-07`: rate limiting returned HTTP `429`; metric `1 -> 2`.
- `EXP-09`: Prometheus loaded 5 alert rules.
- `TRACE`: Tempo returned 5 traces; latest trace ID `34cbd136c721466c488d2c49f059cdf3`.

## Isolated Live Payment and Refund Reconciliation

Isolated records were created with unique run ID `8805145da98c`; no existing
reconciliation finding was updated, resolved, or deleted.

**Normal payment**

- Order: `965e6ccb-d325-44e2-99cd-8c2c3499d399`
- Attempt: `d736e423-9c75-4a61-8cf8-e89cdd9e4a5c`
- Order status: `PAID`
- Summary classification: `CONSISTENT`
- Gross / net / expected: `10000 / 10000 / 10000` paise

**Duplicate collection and corrective refund**

- Order: `b6083cb8-db41-43dc-9ce7-ea80eef181b9`
- Accepted attempt: `acf64c36-84e2-4bb5-b3e5-ea2638382f99`
- Isolated duplicate attempt: `ec6f08e9-fe18-4043-9142-bb7ed52cf134`
- Processor reference: `mock_ref_ec6f08e9`
- Webhook outcome: `DUPLICATE_COLLECTION_DETECTED`
- Refund: `1a627e23-ca37-4d9e-8e70-bf39f05e5df1`, status `SUCCEEDED`
- Summary classification: `CONSISTENT`
- Gross / refunded / net / expected: `25000 / 12500 / 12500 / 12500` paise
- Reconciliation checks: `PAYMENT:CONSISTENT,PAYMENT:CONSISTENT,REFUND:CONSISTENT`

No reconciliation finding exists for either isolated order.

## Historical Evidence Is Separate

The following are **not** current executions and do not count toward the gate result:

| Item | Status | Note |
| --- | --- | --- |
| `EXP-05` simulation benchmark | NOT TESTED | Recorded historically in `docs/phase8-completion-checklist.md`; not re-executed. |
| `EXP-06` refund response-loss benchmark | NOT TESTED | Recorded historically; not re-executed. |
| `EXP-08` telemetry outage | NOT TESTED | Recorded historically; stopping Tempo was not repeated. |
| `EXP-09` alert lifecycle (`pending` state) | NOT TESTED | Raw `docs/evidence/phase8/exp09-recovered.json` is absent from the working tree (preserved in `stash@{0}`). Live rule count was re-checked. |
| Grafana dashboards | NOT TESTED | Screenshots were historically verified; screenshots were not re-verified. |

Raw Phase 8 evidence is intentionally absent from the working tree. It was **not**
sanitized by this work; it remains in `stash@{0}`.

## Reconciliation Findings

The historical baseline documented in `docs/phase8-known-limitations.md` is
`153` `OPEN` and `14` `RESOLVED` findings. Those historical rows were not deleted,
resolved, or rewritten by Phase 9A.

During the restored runtime the observation-only audit added new
`PROCESSOR_UNAVAILABLE` findings for pre-existing PAID orders. Current totals at the
time of this report are `159` `OPEN` / `14` `RESOLVED`:

- `PROCESSOR_NOT_FOUND_REVIEW`: 123
- `UNKNOWN_PROCESSOR_PAYMENT`: 14
- `UNKNOWN_PROCESSOR_REFUND`: 8
- `PROCESSOR_UNAVAILABLE`: 12
- `OPERATION_ID_MISMATCH`: 2

The additional findings were created by the audit against old orders; they were not
caused by the isolated payment/refund verification, and no historical finding was
modified. They remain `OPEN` for owner review.

## Defects Found and Corrected

1. **Acceptance gate ran live tests without readiness gating.** Replaced with
   explicit PostgreSQL, Redis, mock-processor, backend, Prometheus, Tempo, Grafana,
   frontend, and runtime-freshness checks; live tests are skipped as `NOT TESTED`
   when readiness fails.
2. **Missing/failed mandatory checks could be ignored.** Added mandatory check IDs
   and tri-state evaluation; missing, failed, or `NOT TESTED` mandatory checks force
   `FAIL`.
3. **Unbounded commands and REST calls.** Added bounded process timeouts and
   `-TimeoutSec` on live HTTP calls.
4. **Python tests failed on host Python.** The gate now runs the test suite inside
   the rebuilt `payonce-mock-processor` image with the current source mounted.
5. **Historical evidence was presented as current.** Historical items are now a
   separate section and cannot contribute to `PASS`.
6. **`EXP-02` did not verify the outcome counter.** The experiment now waits for
   `payonce_payments_outcomes_total` to increase and requires the order to reach
   `PAID`.
7. **`EXP-07` failed when its metric series did not yet exist.** An empty Prometheus
   result is now treated as baseline `0` (reachable Prometheus), not as an error.
8. **Stale runtime risk.** `start-phase8.ps1` now accepts the Phase 9 branch and
   rebuilds the JAR when it is older than `backend/src/main`; the gate separately
   checks JAR and mock-processor image freshness.
9. **Tracing test silently skipped.** The tracing regression now asserts that the
   tracer and propagator exist instead of returning early.
10. **Duplicate `.env.example` key.** Removed the duplicate
    `PAYONCE_FINANCIAL_AUDIT_ENABLED=true`.

## Remaining Limitations

- Cross-language automated assertion that the Python `SERVER` span's
  `parentSpanId` equals the Java `CLIENT` span ID is still not implemented; Tempo
  retrieval and the Java-side W3C `traceparent` test pass.
- `EXP-05`, `EXP-06`, `EXP-08`, the full `EXP-09` alert lifecycle, and Grafana
  screenshot verification were not re-executed by this gate.
- Raw Phase 8 evidence is absent from the working tree (stash), not sanitized.
- The current `159` `OPEN` findings include historical findings plus audit-created
  `PROCESSOR_UNAVAILABLE` findings for old PAID orders; they were intentionally not
  resolved by this acceptance work.

## Owner Commands

```powershell
# Full corrected gate (self-test included in the script; use -SelfTest separately)
powershell.exe -NoProfile -ExecutionPolicy Bypass -File .\scripts\verify-phase9a.ps1 -SelfTest
powershell.exe -NoProfile -ExecutionPolicy Bypass -File .\scripts\verify-phase9a.ps1 `
  -OutputFile .\results\phase9a-acceptance-gate.json

# Phase 8 compatibility entry point
powershell.exe -NoProfile -ExecutionPolicy Bypass -File .\scripts\verify-phase8.ps1 `
  -OutputFile .\results\phase9a-acceptance-gate.json

# Live experiments only
powershell.exe -NoProfile -ExecutionPolicy Bypass -File .\scripts\run-phase8-experiments.ps1

# Inspect the current findings without changing them
docker exec payonce-postgres psql -U payonce -d payonce -t -A `
  -c "SELECT status || '=' || COUNT(*) FROM financial_reconciliation_findings GROUP BY status ORDER BY status"
```
