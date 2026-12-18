# PayOnce — Phase 9 Deployment Readiness Implementation Checklist

**Branch:** `feature/phase9-deployment-readiness`
**Phase 8 baseline:** `d4568af`
**Scope:** containerization, Compose orchestration, configuration, observability
compatibility, CI, deployment/operational documentation, security hardening,
containerized functional/persistence/performance verification, README and an
extended local acceptance gate.

Legend: `[x]` implemented and verified by a current local execution; `[ ]`
pending owner action or not executed in this environment. No item is marked
complete on historical evidence alone.

## Stage A — Discovery and baseline inspection

- [x] Inspected architecture, existing Compose/observability configuration, env
      template, routes, tests, Playwright specs and existing Phase 9A gate.
- [x] Confirmed existing baseline: Phase 9A gate PASS (`bc1c98a`), Java 70 tests,
      Python 13 tests, Playwright 9 tests, live experiments 7, readiness 10.
- [x] Recorded network constraint (`payonce_default` 172.21.0.0/16 occupied;
      `172.28.0.0/24` free) and tool availability (`trivy`, `gitleaks`,
      `hadolint`, Docker Scout absent).
- [x] Preserved existing financial data, reconciliation findings, stashes,
      owner-modified screenshots and historical result files.

## Stage B — Backend containerization

- [x] `backend/Dockerfile`: multi-stage Maven 3.9 / Temurin 21 build from current
      source; runtime `eclipse-temurin:21-jre-alpine`; non-root `payonce` user;
      `STOPSIGNAL SIGTERM`; OCI labels; no host JAR/Maven repository copied.
- [x] `backend/.dockerignore` excludes build output, IDE files and secrets.
- [x] Graceful shutdown configured (`server.shutdown: graceful`,
      `spring.lifecycle.timeout-per-shutdown-phase: 20s`, Compose
      `stop_grace_period: 30s`).
- [x] Image builds successfully and matches running container; `USER=payonce`.

## Stage C — Frontend containerization and same-origin proxy

- [x] `frontend/Dockerfile`: Node 22 multi-stage build → `nginx:1.27-alpine`;
      BuildKit npm cache mount; OCI labels.
- [x] `frontend/nginx.conf`: serves SPA, proxies only `/v1/` to `backend:8080`,
      Docker DNS resolver with per-request upstream resolution (validates
      standalone via `nginx -t`), SPA fallback, `/healthz`, security headers/CSP
      with exact JSON-LD hash, assets caching.
- [x] Nginx overwrites `X-Forwarded-For` with `$remote_addr`; no actuator or
      processor endpoints are proxied.
- [x] `frontend/.dockerignore`, `frontend/src/lib/api/client.ts` same-origin
      production base with Vite development fallback to `http://localhost:8080`.
- [x] `nginx -t` passes on the built image; SPA fallback and proxy isolation
      verified at runtime.

## Stage D — Compose orchestration

- [x] `docker-compose.yml`: core services `postgres`, `redis`, `mock-processor`,
      `backend`, `frontend`; `prometheus`, `tempo`, `grafana` under the
      `observability` profile.
- [x] Distinct container names unchanged (`payonce-*`); named volumes preserved
      (`payonce_pgdata`, `payonce_mockdata`, `payonce_promdata`,
      `payonce_grafanadata`).
- [x] Dedicated network `payonce` with subnet `172.28.0.0/24`; frontend fixed
      address `172.28.0.10`; backend trusts only loopback + frontend proxy.
- [x] All host-published ports bound to `127.0.0.1` in config and running
      containers; healthchecks and `depends_on` conditions for core services;
      memory limits; `stop_grace_period`.
- [x] Service DNS used inside network (`postgres:5432`, `redis:6379`,
      `mock-processor:8090`, `backend:8080`, `tempo:4318`).
- [x] Existing volumes retained across the transition; no `down -v` run.

## Stage E — Environment and configuration

- [x] `.env.example` documents ports, PostgreSQL, Redis, mock processor, webhook
      and internal tokens, JWT/TTLs, trusted proxies, CORS, rate limits,
      financial audit, Prometheus token, OTLP/Tempo, Grafana, frontend API base,
      image metadata and test datasource.
- [x] Development-only warning and explicit replacement requirements documented.
- [x] `.env` ignored by Git and not tracked; `PAYONCE_TRUSTED_PROXIES` includes
      the fixed frontend address.
- [x] Backend Prometheus scrape token default aligned with Prometheus config
      (`dev-prometheus-scrape-token-change-me`).

## Stage F — Observability compatibility

- [x] Prometheus scrapes `backend:8080/actuator/prometheus` with
      `X-Prometheus-Token`; config and 5 alert rules validated by `promtool`.
- [x] `/actuator/prometheus` rejects missing/invalid token (`401`) and accepts
      the configured token (`200` with `payonce_` metrics); Prometheus target
      `up{job="payonce-backend"}=1`.
- [x] Tempo OTLP endpoint `http://tempo:4318/v1/traces`; `/ready` returns ready;
      traces retrieved from Tempo by the gate and live experiment.
- [x] Grafana health `database=ok`; provisioning/dashboards preserved.
- [x] Mock processor OTLP endpoint set to Tempo service hostname.

## Stage G — CI workflow

- [x] `.github/workflows/ci.yml` defines backend Java 21 tests with PostgreSQL
      `payonce_test` and Redis services, Python 3.12 unittest, Node 22 frontend
      build, and container build + core/observability startup + proxy/security/
      Prometheus smoke checks + Playwright E2E.
- [x] Workflow statically validated and included in the gate.
- [ ] Hosted GitHub Actions run: **not executed** from this environment; push and
      observe on GitHub is an owner action.

## Stage H — Deployment documentation

- [x] `docs/deployment-guide.md`: deployment model, prerequisites, configuration,
      required production secrets, container networking, quick start, image
      details, post-deploy verification, backup/restore, upgrades/rollback,
      observability, CI, troubleshooting and limitations.

## Stage I — Operational runbook and limitations

- [x] `docs/operational-runbook.md`: service health map, start/restart, readiness,
      backup, read-only financial inspection, incident playbooks (backend down,
      outbox backlog, reconciliation findings, duplicate/refund failures,
      telemetry outage, rate limiting, 502, port conflict), release/rollback and
      guardrails.
- [x] `docs/phase8-known-limitations.md` preserved and extended with Phase 9
      status/limitations.

## Stage J — Security hardening and runtime verification

- [x] Non-root backend container; loopback-only published ports verified from
      Compose config and running `docker ps`.
- [x] Same-origin API proxy isolation verified (`/actuator` not proxied), CSP and
      security headers verified on `/`.
- [x] `X-Forwarded-For` overwrite + trusted-proxy allowlist verified by
      configuration and review; rate limiting kept enabled.
- [x] Monitoring endpoint authentication verified (`401`/`200`).
- [x] `git diff --check` and `.env` hygiene checks pass.
- [ ] Container CVE/secret scanning (`trivy`/`gitleaks`/`hadolint`/Docker Scout):
      not installed, **NOT TESTED**; no PASS claimed.
- [ ] Public TLS/DNS/host firewall deployment: not performed; documentation only.

## Stage K — Containerized functional verification

- [x] `scripts/verify-phase9-runtime.ps1` creates isolated orders with unique run
      IDs and covers:
  - [x] normal successful payment through the frontend Nginx proxy (`PAID`,
        `CONSISTENT`);
  - [x] DROP response-loss recovery to `PAID` with one consistent summary;
  - [x] `SETTLE_SUCCESS` → `PAID`;
  - [x] `SETTLE_FAILURE` → `FAILED`;
  - [x] order and attempt idempotency replays (one order/attempt persisted,
        conflicting replay `422`);
  - [x] duplicate collection webhook → `DUPLICATE_COLLECTION_DETECTED` →
        automatic corrective refund `SUCCEEDED` → summary `CONSISTENT` with
        gross `2x`, refunded `1x`, net `1x` and reconciliation checks;
  - [x] merchant accounting summaries include the isolated orders; the harness
        performs read-only finding observations and does not edit/delete
        historical findings (backend reconciliation may update metadata or
        auto-resolve findings independently; observed counts are recorded in
        the acceptance report).
- [x] Playwright E2E against the containerized frontend (9 tests, including
      Phase 9A auth/recovery coverage).
- [x] Phase 8 live experiments re-run against the containerized stack (7/7).

## Stage L — Persistence verification

- [x] Runtime script restarts `postgres`, `redis`, `mock-processor`, `backend`
      and `frontend` via `docker compose restart` (volumes preserved) and verifies
      post-restart readiness, persisted order status, refund and financial
      summary, and mock processor ledger payments.
- [x] Named volumes exist and PostgreSQL order data and mock SQLite ledger are
      present after the transition.
- [x] Flyway schema latest successful version 14.

## Stage M — Performance verification

- [x] `scripts/perf-phase9.ps1` implements a bounded sequential local benchmark
      (warmup 2, measured 12 orders, `SUCCESS`, concurrency 1) below the
      checkout rate limit, recording p50/p95 for order create, attempt submit,
      payment completion, frontend proxy health and homepage.
- [x] Results written to `results/phase9-performance.json`; documented as a
      laptop sandbox smoke measurement, not production capacity.

## Stage N — Recruiter-ready README

- [x] `README.md` with sandbox disclaimer, Mermaid architecture flowchart,
      payment-recovery sequence diagram, technology stack, verified quick start
      and demo, test/evidence commands, CI notes, repository layout,
      documentation index, honest benchmark note, limitations and license note
      (no license file present).
- [x] No fabricated benchmark, CI or deployment claims.

## Stage O — Extended acceptance gate

- [x] `scripts/verify-phase9.ps1` with 50 mandatory checks spanning branch,
      container files, nginx config, Compose config/loopback/volumes/network,
      CI, env template, docs, image builds/freshness/non-root, Java/Python/
      frontend/Playwright/live experiments, Prometheus config/rules/auth/target,
      frontend proxy/SPA/actuator isolation/security headers, Tempo/Grafana,
      eight containerized runtime scenarios, performance, data/findings
      preservation, Flyway and git hygiene.
- [x] Tri-state (`PASS`/`FAIL`/`NOT TESTED`) evaluation; missing/failed/NOT
      TESTED mandatory check fails the gate.
- [x] Controlled self-test rejects failed, missing and NOT TESTED mandatory
      cases; evaluate mode re-scores a results JSON file.
- [x] Bounded command timeouts; historical/owner-pending evidence reported
      separately and excluded from PASS.

## Stage P — Final regression and gate execution

- [ ] Execute `scripts/verify-phase9.ps1 -SelfTest`.
- [ ] Execute the complete final regression through
      `scripts/verify-phase9.ps1 -OutputFile results/phase9-acceptance-gate.json`
      and record exact outcomes in the acceptance report.

## Stage Q — Acceptance report finalization

- [ ] Write/refresh `docs/phase9-acceptance-report.md` with sections A–N from
      actual final-gate and standalone evidence, including limitations and owner
      actions; verify `git diff --check`.
