# Phase 8 Known Limitations

1. **Unresolved Reconciliation Findings**: At the last audit, PostgreSQL `financial_reconciliation_findings` contained `153` `OPEN` findings (`123` `PROCESSOR_NOT_FOUND_REVIEW`, `14` `UNKNOWN_PROCESSOR_PAYMENT`, `8` `UNKNOWN_PROCESSOR_REFUND`, `6` `PROCESSOR_UNAVAILABLE`, `2` `OPERATION_ID_MISMATCH`) and `14` `RESOLVED` findings (`0` duplicates). Full historical provenance per finding was not traced.
2. **Automated Tracing Parenting Assertions**: Live Java `CLIENT` -> Python `SERVER` tracing was verified in Tempo (`9ff5f021dbaf7462116838f18134a890`), but an automated unit/integration test asserting `Python SERVER parentSpanId == Java CLIENT spanId` in-memory is not yet implemented.
3. **DROP Recovery Metric Accuracy**: `EXP-02` reached `PAID`, but `payonce_payments_outcomes_total` remained unchanged (`63->63`) during the experiment run.
4. **Expired Checkout Authorization Recovery UX**: Dedicated recovery state in `CheckoutPage.tsx` after checkout token expiration and its Playwright test are pending.
5. **Intermediate Alert `pending` State**: `PayOnceBackendDown` `FIRING -> INACTIVE` was captured (`docs/evidence/phase8/exp09-recovered.json`), while the intermediate `pending` state was not captured.
6. **Acceptance Gate Coverage**: `scripts/verify-phase8.ps1` runs Java, Python, Frontend build, Playwright E2E, live health checks, and `run-phase8-experiments.ps1`, but does not yet enforce `EXP-05`, `EXP-06`, `EXP-08`, `EXP-14`, or Grafana screenshot checks in a single gate.

## Phase 9 Deployment Readiness Update (2026-12-17)

The six items above are preserved as the historical Phase 8 record and were not
rewritten. Current Phase 9 status:

1. **Historical reconciliation findings** remain in PostgreSQL by design. The
   earlier snapshot was `153 OPEN / 14 RESOLVED`; the current counts recorded by
   the Phase 9 gate are in `results/phase9-acceptance-gate.json` and
   [docs/phase9-acceptance-report.md](phase9-acceptance-report.md). The Phase 9
   verification harness makes read-only observations and does not edit, resolve
   or delete findings; the running backend's observation-only financial audit
   may add findings or update/auto-resolve findings independently while it
   re-checks older orders.
2. **Automated Java `CLIENT` -> Python `SERVER` span-parent assertion** remains
   unimplemented. Live traces are retrieved from Tempo but the in-memory parent
   assertion is still pending.
3. **DROP recovery metric accuracy** (`63->63` in the historical Phase 8 run) was
   re-tested in Phase 9A and in the live experiments; the outcome counter now
   increments (`16->17` in the recorded 9A run). The historical note is kept for
   provenance.
4. **Expired checkout authorization recovery UX** is unchanged; Phase 9A added
   auth/recovery coverage but dedicated expired-checkout UI state is still pending.
5. **Intermediate alert `pending` state** was not captured; historical evidence
   remains in the absent-by-design stash artifact, as recorded in the 9A report.
6. **Acceptance gate coverage** now has two layers: the Phase 9A gate
   (`scripts/verify-phase9a.ps1`, 18 mandatory checks) and the extended Phase 9
   gate (`scripts/verify-phase9.ps1`, 50 mandatory checks including containerized
   functional, refund, restart-persistence, proxy, monitoring-auth, observability
   and bounded performance checks).

Additional Phase 9 limitations:

7. **Hosted CI not executed**: `.github/workflows/ci.yml` is defined and
   statically validated locally, but the GitHub Actions run has not been executed
   from this environment. Pushing the branch and observing the hosted run is an
   owner action.
8. **Public deployment not performed**: no public host, DNS, TLS certificate or
   rotated production secrets are configured. The deployment guide documents the
   required steps; only a local loopback-bound Docker Compose stack was verified.
9. **Container/secret scanning not executed**: `trivy`, `gitleaks`, `hadolint`
   and Docker Scout were not available in this environment. No CVE or secret-scan
   PASS is claimed; local `npm audit --omit=dev` reported 0 production
   vulnerabilities while full `npm audit` reported dev-tooling advisories that
   were not force-upgraded.
10. **Container runtime users**: the backend runtime image runs as non-root
    `payonce`. The official `nginx:1.27-alpine` frontend image starts the master
    process as root to bind container port 80; worker processes run as the
    unprivileged `nginx` user. The mock processor image currently runs as the
    image default root user because its `Dockerfile` does not define a `USER`;
    running it as an unprivileged user and a read-only/non-root Nginx image are
    future hardening options.
11. **Tempo trace storage is ephemeral**: Tempo runs without a persistent named
    volume because the image's non-root user cannot initialize a root-owned named
    volume; traces are retained for the container lifetime only. Prometheus and
    Grafana use named volumes.
12. **Development secrets in tracked templates**: `.env.example`, Compose defaults
    and the Prometheus scrape configuration contain development placeholders for
    reproducibility. They must be rotated before any public exposure, and
    `PAYONCE_WEBHOOK_REQUIRE_EXPLICIT_SECRET=true` must be set in deployment.
13. **Single-host architecture**: no Kubernetes, Terraform, Kafka, multi-zone
    failover or zero-downtime deployment; TLS/HSTS must be terminated by an
    external reverse proxy.
