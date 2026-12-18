# PayOnce

**A payment-reliability engineering project: idempotent checkout, durable recovery, automatic duplicate refunds, financial reconciliation and observability.**

> **Sandbox only — no real money.** PayOnce talks to an independent, local Python
> mock payment processor. It does not integrate a real payment gateway, does not
> process real card data and is not PCI compliant. It exists to demonstrate and
> test payment failure handling end to end: duplicate submissions, lost processor
> responses, delayed webhooks, duplicate collections, corrective refunds, worker
> crashes, reconciliation and observability.

[![CI](https://github.com/OWNER/payonce/actions/workflows/ci.yml/badge.svg)](.github/workflows/ci.yml)
*(badge owner/repo placeholder — the hosted workflow has not been executed from this local environment; see [CI](#ci) below)*

## Architecture

```mermaid
flowchart LR
    Browser[Customer / Merchant browser] -->|HTTP :5173| FE[Frontend container<br/>Nginx + React SPA]
    FE -->|"/v1/ proxy (same origin)"| BE[Backend container<br/>Spring Boot 21 modular monolith]
    BE -->|JDBC| PG[(PostgreSQL 16<br/>orders, attempts, outbox,<br/>refunds, summaries, findings)]
    BE -->|rate limits, refresh tokens| RD[(Redis 7)]
    BE -->|HTTP + HMAC webhooks| MP[Mock processor container<br/>Python, SQLite WAL ledger]
    BE -->|OTLP HTTP traces| TEMPO[(Tempo)]
    PROM[Prometheus] -->|"scrape /actuator/prometheus<br/>X-Prometheus-Token"| BE
    GRAF[Grafana] --> PROM
    GRAF --> TEMPO
    subgraph Compose network 172.28.0.0/24
        FE
        BE
        PG
        RD
        MP
    end
```

The frontend publishes the only user-facing entry point. In the local Compose
file every published port (including the frontend) is bound to `127.0.0.1`; a
public deployment must place a TLS-terminating reverse proxy in front of the
frontend and keep backend, databases, mock processor and observability ports
private. See [docs/deployment-guide.md](docs/deployment-guide.md).

### Payment recovery sequence (lost processor response)

```mermaid
sequenceDiagram
    autonumber
    participant C as Customer UI
    participant F as Nginx frontend :5173
    participant B as Backend (orders/attempts/outbox)
    participant P as Mock processor :8090
    participant R as Reconciliation / refund worker
    participant W as Webhook receiver
    participant DB as PostgreSQL

    C->>F: POST /v1/orders (Idempotency-Key)
    F->>B: proxy /v1/orders
    B->>DB: INSERT order (unique stall_id + idempotency_key, request_hash)
    B-->>C: orderId + checkoutToken
    C->>F: POST /v1/orders/{id}/attempts (Idempotency-Key, X-Checkout-Token)
    F->>B: proxy
    B->>DB: create single active attempt + pending transition + outbox task
    B->>P: POST /payments (processor may charge)
    P--xB: response lost (simulateMode=DROP / timeout)
    Note over B,DB: Attempt stays unresolved; outbox/reconciliation<br/>polls processor by operation ID with fencing
    P-->>B: signed webhook (eventId, processorRef) — retried/verified
    W->>B: verify HMAC + timestamp + event_id dedup
    B->>DB: central transition engine (SELECT ... FOR UPDATE)
    B->>DB: order -> PAID, attempt -> SUCCEEDED (idempotent)
    R->>P: periodic reconciliation / duplicate detection
    R->>DB: financial summary + findings (CONSISTENT / discrepancy)
    alt duplicate collection detected
        R->>DB: create durable refund task (one per attempt+reason)
        R->>P: idempotent refund execution with fencing + retry
        R->>DB: refund SUCCEEDED; summary gross 2x, refunded 1x, net 1x
    end
```

Design invariants:

- **Idempotency everywhere**: order/attempt create keys with request-hash conflict
  detection, unique constraints, webhook `event_id` deduplication, idempotent
  processor/refund operations.
- **Single writer for order state**: a central transition engine owns
  `orders.status` changes under row locks; workers use fencing tokens.
- **Transactional outbox**: side effects are persisted with state changes and
  retried rather than lost on crash.
- **Durable refunds and reconciliation**: duplicate successful collections trigger
  exactly one corrective refund per attempt/reason; reconciliation findings are
  append-only evidence and are never mass-resolved or deleted.
- **Fail-closed security**: JWT auth with merchant ownership checks, checkout
  tokens, HMAC-signed processor webhooks, monitoring token, Redis-backed login /
  registration / refresh / checkout rate limits, trusted-proxy-only
  `X-Forwarded-For`, security headers and CSP.

## Technology stack

| Layer | Technology |
| --- | --- |
| Backend | Java 21, Spring Boot 3.4, Maven Wrapper, Spring Security, JDBC, Flyway |
| Frontend | React 18, TypeScript, Vite 5, React Router, Nginx 1.27 (container) |
| Data | PostgreSQL 16, Redis 7.4 |
| Processor | Python 3.12 HTTP server + SQLite WAL ledger (mock only) |
| Observability | Prometheus, Tempo (OTLP), Grafana dashboards and alert rules |
| Containers | Multi-stage Dockerfiles, Docker Compose, non-root backend runtime |
| Tests | JUnit integration tests, Python unittest, Playwright E2E, PowerShell gates |
| CI | GitHub Actions (`.github/workflows/ci.yml`), not yet run on GitHub |

## Quick start (containerized)

Prerequisites: Docker Desktop/Engine with Compose v2, free local ports `5173`,
`8080`, `8090`, `5432`, `6379` (plus `9090`, `3000`, `3200`, `4318` for
observability). The images build from source; no host Java/Node/Python is required.

```powershell
# Optional: review and copy development configuration (never commit .env).
Copy-Item .env.example .env

# Build and start PostgreSQL, Redis, mock processor, backend and frontend.
docker compose up -d --build

# Wait for readiness.
Invoke-RestMethod http://localhost:5173/v1/health   # via frontend proxy
Invoke-RestMethod http://localhost:8080/v1/health   # direct loopback API
Invoke-RestMethod http://localhost:8090/health      # mock processor

# Start optional Prometheus + Tempo + Grafana.
docker compose --profile observability up -d
```

Open <http://localhost:5173>. The `/demo` route (and `/checkout/:orderId`) runs a
sandbox checkout through the mock processor. Registering a merchant account at
`/register` unlocks the merchant dashboard (`/dashboard`) and admin view
(`/admin` for a seeded admin, if configured).

Or run the Windows convenience wrapper, which builds and waits for health:

```powershell
powershell.exe -NoProfile -ExecutionPolicy Bypass -File .\start-payonce.ps1
```

Development URLs (loopback only):

| URL | Purpose |
| --- | --- |
| `http://localhost:5173` | Frontend SPA + same-origin `/v1/` reverse proxy |
| `http://localhost:8080/v1/health` | Backend API health |
| `http://localhost:8090/health` | Mock processor health |
| `http://localhost:9090` | Prometheus (`observability` profile) |
| `http://localhost:3200` | Tempo query API (`observability` profile) |
| `http://localhost:3000` | Grafana (`observability` profile; dev credentials in `.env`) |

Useful day-to-day commands:

```powershell
docker compose ps
docker compose --profile observability ps
docker compose logs --tail=200 backend
docker compose restart backend
docker compose --profile observability down   # stops containers, keeps data volumes
```

**Never run `docker compose down -v`** on an environment whose financial data
must be preserved: it deletes named volumes (`payonce_pgdata`, `payonce_mockdata`,
plus observability volumes).

## Demo and manual verification

1. Open `http://localhost:5173/demo` and pay the sandbox order; it reaches `PAID`.
2. In the merchant UI, explore orders, refunds and reconciliation.
3. To observe a lost processor response recovery, use the API with
   `simulateMode=DROP` (see [scripts/verify-phase9-runtime.ps1](scripts/verify-phase9-runtime.ps1)):
   the order still settles to `PAID` through recovery.
4. To observe duplicate collection correction, a second successful collection
   against the same order produces `DUPLICATE_COLLECTION_DETECTED`, a corrective
   refund and a `CONSISTENT` summary with gross `2x`, refunded `1x`, net `1x`.
5. Historical reconciliation findings are intentionally preserved as evidence;
   new isolated test orders must not modify or resolve them.

## Tests and evidence

Run these from the repository root (PowerShell on Windows):

```powershell
# Backend tests (Java 21; needs payonce_test database and Redis).
cd backend; .\mvnw.cmd test; cd ..

# Mock processor tests.
docker run --rm --network none -v "${PWD}\mock-processor:/app" -w /app payonce-mock-processor python -m unittest -v test_processor.py

# Frontend production build and Playwright E2E (Node 22+, backend + frontend running).
cd frontend; npm run build; npx playwright test --reporter=list; cd ..

# Containerized runtime scenarios (normal, DROP, SETTLE_*, idempotency,
# duplicate collection + refund, reconciliation, restart persistence).
powershell.exe -NoProfile -ExecutionPolicy Bypass -File .\scripts\verify-phase9-runtime.ps1

# Bounded local latency benchmark (not a capacity claim).
powershell.exe -NoProfile -ExecutionPolicy Bypass -File .\scripts\perf-phase9.ps1

# Full Phase 9 acceptance gate (self-test and evaluate modes supported).
powershell.exe -NoProfile -ExecutionPolicy Bypass -File .\scripts\verify-phase9.ps1 -SelfTest
powershell.exe -NoProfile -ExecutionPolicy Bypass -File .\scripts\verify-phase9.ps1 `
  -OutputFile .\results\phase9-acceptance-gate.json
```

Latest verified evidence is recorded in
[docs/phase9-acceptance-report.md](docs/phase9-acceptance-report.md), with
machine-readable results under `results/`:

- `results/phase9a-acceptance-gate.json` — Phase 9A baseline gate (18 mandatory checks).
- `results/phase9-runtime-verification.json` — containerized functional/refund/restart scenarios.
- `results/phase9-performance.json` — bounded local latency samples.
- `results/phase9-acceptance-gate.json` — extended Phase 9 gate.

### Tested baseline (current branch)

| Suite | Result |
| --- | --- |
| Backend JUnit tests | **70 passed**, 0 failed, 0 skipped |
| Mock processor unittest | **13 passed**, 0 failed |
| Frontend production build | **PASS** |
| Playwright E2E (9 tests) | **9 passed**, 0 failed, 0 skipped |
| Phase 8 live experiments (`scripts/run-phase8-experiments.ps1`) | **7/7 passed** |
| Phase 9 containerized runtime scenarios | **8/8 passed** (see final report) |
| Phase 9 acceptance gate (50 mandatory checks) | **PASS** (see final report) |

Playwright note: the first standalone local Playwright run had 2 transient
failures caused by timing and the direct-backend rate-limit window; after a
61-second cooldown the rerun passed 9/9, and the acceptance gate's
containerized Playwright run also passed 9/9. Rate limits were not weakened.
These are local workflow results, not a hosted GitHub Actions run.

Historical benchmarks in `results/e1_*.json`, `results/e3_idempotency.json`,
`results/e6_refunds.json` and `simulation/results/e6_phase4_results.json` are
earlier evidence and are not re-labelled as current runs. Raw Phase 8 evidence
files that are absent from the working tree are preserved in Git stash, not
deleted or replaced.

### Performance note

`scripts/perf-phase9.ps1` runs a small, sequential, rate-limit-safe checkout
workload against the local containerized stack on Docker Desktop and records
p50/p95 for order creation, attempt submission, payment completion and frontend
proxy latency. It is a reproducible smoke-level measurement for a laptop sandbox,
not a production throughput, soak or capacity benchmark. Results:
`results/phase9-performance.json`.

## CI

[`.github/workflows/ci.yml`](.github/workflows/ci.yml) is defined for GitHub
Actions:

- **backend-tests** — Java 21 with PostgreSQL (`payonce_test`) and Redis service containers.
- **python-tests** — Python 3.12 mock processor unittest suite.
- **frontend-build** — Node 22 `npm ci` + production build.
- **container-e2e** — Compose config validation, image builds, full stack startup
  including observability, same-origin proxy/CSP/proxy-isolation/prometheus-auth
  smoke assertions, then Playwright E2E against the containerized stack.

The workflow was authored and validated locally where possible, but **the remote
GitHub Actions run has not been executed from this environment**. Pushing the
branch and confirming the hosted run is an owner action.

## Repository layout

```text
backend/          Spring Boot API, workers, Flyway migrations, Dockerfile
frontend/         React + TypeScript SPA, Nginx config, Playwright tests, Dockerfile
mock-processor/   Python sandbox processor, SQLite ledger, Dockerfile, unittest
observability/    Prometheus config/alerts, Tempo config, Grafana provisioning
scripts/          Acceptance gates, runtime verification, perf, experiments, startup
results/          Machine-readable evidence (current and historical)
simulation/       Historical experiments and benchmark artifacts
docs/             Architecture, deployment, runbook, security, phase reports
docker-compose.yml  Core stack + optional observability profile
.env.example      Documented development configuration placeholders
```

## Documentation

- [Deployment guide](docs/deployment-guide.md) — deployment model, secrets, backup/restore, upgrades, CI.
- [Operational runbook](docs/operational-runbook.md) — service health, incident playbooks, guardrails.
- [Security architecture](docs/security-architecture.md) and [API authorization matrix](docs/api-authorization-matrix.md).
- [Observability architecture](docs/observability-architecture.md), [metrics catalog](docs/metrics-catalog.md), [distributed tracing](docs/distributed-tracing.md).
- [Phase 9 acceptance report](docs/phase9-acceptance-report.md) and [implementation checklist](docs/phase9-implementation-checklist.md).
- [Phase 9A acceptance report](docs/phase9a-acceptance-report.md).
- [Phase 8 completion checklist](docs/phase8-completion-checklist.md) and [known limitations](docs/phase8-known-limitations.md).
- [Verification report](docs/verification-report.md) (historical phases).

## Known limitations and non-goals

- **Sandbox only**: no real payment provider, no real money, no PCI scope.
- **Single-host Compose**: no Kubernetes, Terraform, Kafka, multi-zone failover
  or zero-downtime blue/green deployment. TLS/HSTS is expected from an external
  reverse proxy.
- **Development secrets**: `.env.example` and Compose defaults are dev-only
  placeholders. Rotate every secret before any public deployment and set
  `PAYONCE_WEBHOOK_REQUIRE_EXPLICIT_SECRET=true`.
- **Container runtime users**: the backend runs as non-root `payonce`. In the
  frontend container, the Nginx master process runs as root to bind port 80 and
  workers run as `nginx`. The mock processor image currently runs as its default
  root user (no `USER` in its Dockerfile); non-root mock and Nginx images remain
  future hardening options.
- **Hosted CI and public deployment**: not executed/claimed here; owner actions.
- **Container/secret scanning**: `trivy`, `gitleaks`, `hadolint` and Docker Scout
  were not installed in the verification environment, so no CVE/secret-scan PASS
  is claimed.
- **Historical reconciliation findings** remain open as evidence by design; see
  [docs/phase8-known-limitations.md](docs/phase8-known-limitations.md) and the
  final report for current counts.
- **No license file** is present in this repository; add one before external
  distribution if desired.
- `npm audit --omit=dev` reported 0 production vulnerabilities; full `npm audit`
  (including dev tooling) reported advisories that were not force-upgraded during
  Phase 9. Review with `npm audit` before release.

## License

No license file is included in this repository. All rights are reserved by the
repository owner unless a license is added.
