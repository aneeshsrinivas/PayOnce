# PayOnce Deployment Guide

> **Sandbox only.** PayOnce is a payment-reliability engineering project. It uses a
> mock processor and never moves real money. This guide prepares a reproducible,
> containerized deployment; it does not claim that a public deployment has been
> performed. Public hosting, DNS, TLS certificates and secret rotation remain owner
> actions.

## 1. Deployment model

The supported deployment unit is a single Docker Compose host running the core
stack:

| Service | Internal address | Host publication | Purpose |
| --- | --- | --- | --- |
| `frontend` | `frontend:80` | `127.0.0.1:5173` (local only) | Nginx-served React SPA and same-origin `/v1/` reverse proxy |
| `backend` | `backend:8080` | `127.0.0.1:8080` (local only) | Spring Boot API, workers and actuator |
| `mock-processor` | `mock-processor:8090` | `127.0.0.1:8090` (local only) | Independent Python sandbox processor |
| `postgres` | `postgres:5432` | `127.0.0.1:5432` (local only) | Durable financial state |
| `redis` | `redis:6379` | `127.0.0.1:6379` (local only) | Rate limiting and refresh-token state |
| `prometheus` | `prometheus:9090` | `127.0.0.1:9090` | Metrics (optional `observability` profile) |
| `tempo` | `tempo:4318` / `tempo:3200` | `127.0.0.1:4318` / `:3200` | OTLP trace ingestion and query (optional) |
| `grafana` | `grafana:3000` | `127.0.0.1:3000` | Dashboards (optional) |

The browser talks only to the frontend. Nginx serves the SPA and proxies only
`/v1/` to `backend:8080`; actuator endpoints are not proxied. PostgreSQL, Redis,
the mock processor and observability ports are published to host loopback for local
development and must not be exposed publicly.

For a public host, place a TLS-terminating reverse proxy (Caddy, Nginx or a cloud
load balancer) in front of the frontend and allow only `80/443` through the host
firewall. Do not publish `8080`, `8090`, `5432`, `6379`, `9090`, `3000`, `3200`
or `4318` to the Internet.

### Port exposure review (especially PostgreSQL)

Every published port in `docker-compose.yml` is explicitly bound to `127.0.0.1`
and this is asserted by the Phase 9 gate. PostgreSQL (`127.0.0.1:5432`) is
published to host loopback only for local diagnostics and host-run backend tests
(`payonce_test`); the backend container itself always connects over the Compose
network to `postgres:5432`. Never change a port mapping to `0.0.0.0:5432` or a
bare `"5432:5432"` (Docker would bind all interfaces), never expose PostgreSQL,
Redis, the mock processor or observability ports through a public firewall, and
verify with `docker compose config` and `docker ps --format "table {{.Names}}\t{{.Ports}}"`
after any Compose edit. Docker's port publishing can bypass host firewall rules
on some Linux setups, so loopback binding is the primary control. On a public
host, if host-side database access is not required, remove the PostgreSQL
`ports:` entry (or use a private Compose override) so the database is reachable
only from the Compose network; keep a verified backup before changing the stack.

## 2. Prerequisites

- Docker Engine or Docker Desktop with Compose v2.
- Recommended local resources: 4 GB free RAM for the core stack; 8 GB total for
  core plus the observability profile.
- Optional host tooling for tests: Java 21, Node.js 22+, Python 3.12.
- Free host loopback ports: `5173`, `8080`, `8090`, `5432`, `6379`; add `9090`,
  `3000`, `3200`, `4318` when the observability profile is enabled.

Check versions:

```powershell
docker version
docker compose version
```

## 3. Configuration

Copy the development template and edit it:

```powershell
Copy-Item .env.example .env
```

`.env` is ignored by Git. Never commit it. The defaults are deliberately
development-only placeholders.

### Required before a public deployment

| Variable | Requirement |
| --- | --- |
| `POSTGRES_PASSWORD` | Strong unique password; not the development default. |
| `WEBHOOK_SECRET` | High-entropy HMAC secret shared by backend and mock processor. |
| `INTERNAL_LEDGER_TOKEN` | High-entropy internal processor token. |
| `PAYONCE_JWT_SECRET` | At least 32 bytes of high-entropy secret material. |
| `PAYONCE_PROMETHEUS_TOKEN` | High-entropy scrape token; must match `observability/prometheus/prometheus.yml`. |
| `PAYONCE_WEBHOOK_REQUIRE_EXPLICIT_SECRET` | Set to `true` so startup fails if `WEBHOOK_SECRET` is still the default. |
| `CORS_ALLOWED_ORIGINS` | The public frontend origin only, e.g. `https://payonce.example`. |
| `GRAFANA_ADMIN_PASSWORD` | Strong password if the observability profile is enabled. |

Generate secrets locally, for example:

```powershell
[Convert]::ToBase64String([Security.Cryptography.RandomNumberGenerator]::GetBytes(32))
```

### Container networking values

Compose supplies container-safe values automatically:

- Backend datasource: `jdbc:postgresql://postgres:5432/<POSTGRES_DB>`
- Redis: `redis:6379`
- Processor URL: `http://mock-processor:8090`
- Processor webhook callback: `http://backend:8080/v1/webhooks/processor`
- OTLP endpoint: `http://tempo:4318/v1/traces`
- Prometheus target: `backend:8080`
- Trusted reverse proxy: the fixed frontend address `172.28.0.10` on the
  dedicated `172.28.0.0/24` Compose network.

The fixed frontend address is required so the backend only trusts
`X-Forwarded-For` from the actual reverse proxy. Nginx overwrites the header with
the client address it observes, preventing a client from spoofing its rate-limit
identity.

## 4. Local quick start

```powershell
# Build images from the current source and start the core stack.
docker compose up -d --build

# Wait for readiness.
Invoke-RestMethod http://localhost:8080/v1/health
Invoke-RestMethod http://localhost:5173/v1/health
Invoke-RestMethod http://localhost:8090/health
```

Open <http://localhost:5173>. The `/demo` route runs a sandbox checkout against
the mock processor. No real payment credentials are accepted or required.

Start the optional observability profile:

```powershell
docker compose --profile observability up -d
```

Grafana: <http://localhost:3000> (development credentials come from `.env`).
Prometheus: <http://localhost:9090>. Tempo query API: <http://localhost:3200>.

## 5. Build and image details

```powershell
docker compose build --pull backend frontend mock-processor
docker images --format "{{.Repository}}:{{.Tag}} {{.Size}}" | Select-String payonce
```

- Backend: multi-stage Maven build on Java 21, runtime on `eclipse-temurin:21-jre-alpine`,
  non-root `payonce` user, graceful shutdown and `SIGTERM`.
- Frontend: multi-stage Node 22 build, Nginx 1.27 runtime, SPA fallback,
  same-origin `/v1/` proxy, CSP and security headers, `/healthz`.
- Mock processor: Python 3.12 slim image, non-persistent container filesystem,
  SQLite ledger on the `mockdata` named volume.

Images carry OCI labels (`title`, `description`, `version`, `revision`). Pass
`APP_VERSION` and `GIT_SHA` in `.env` or the build environment to stamp a release.

## 6. Verification after deployment

```powershell
# Same-origin API through the frontend proxy.
Invoke-RestMethod http://localhost:5173/v1/health

# Direct API readiness (local only).
Invoke-RestMethod http://localhost:8080/v1/health

# Monitoring authentication: expect 401 without the token and 200 with it.
try { Invoke-WebRequest http://localhost:8080/actuator/prometheus -UseBasicParsing } catch { $_.Exception.Response.StatusCode.value__ }
Invoke-WebRequest http://localhost:8080/actuator/prometheus -UseBasicParsing `
  -Headers @{ "X-Prometheus-Token" = $env:PAYONCE_PROMETHEUS_TOKEN } | Select-Object StatusCode

# Containerized functional, refund/reconciliation and restart-persistence checks.
powershell.exe -NoProfile -ExecutionPolicy Bypass -File .\scripts\verify-phase9-runtime.ps1

# Bounded local performance evidence (not a capacity claim).
powershell.exe -NoProfile -ExecutionPolicy Bypass -File .\scripts\perf-phase9.ps1

# Full acceptance gate.
powershell.exe -NoProfile -ExecutionPolicy Bypass -File .\scripts\verify-phase9.ps1 `
  -OutputFile .\results\phase9-acceptance-gate.json
```

## 7. Data, backup and restore

Persistent named volumes:

- `payonce_pgdata` — PostgreSQL financial state.
- `payonce_mockdata` — mock processor SQLite ledger.
- `payonce_promdata`, `payonce_grafanadata` — observability data. Tempo trace blocks are ephemeral inside the container.

Back up PostgreSQL before upgrades:

```powershell
New-Item -ItemType Directory -Force .\backups | Out-Null
docker exec payonce-postgres pg_dump -U payonce -d payonce -Fc -f /tmp/payonce.dump
docker cp payonce-postgres:/tmp/payonce.dump .\backups\payonce.dump
docker exec payonce-postgres rm -f /tmp/payonce.dump
```

Restore into a fresh database after review; never overwrite production financial
state without a verified backup and owner approval. The mock ledger file lives at
`/data/mock_ledger.db` inside the `mockdata` volume.

Never run `docker compose down -v` against an environment whose financial data
must be preserved. `down -v` deletes named volumes.

## 8. Upgrades and rollback

1. Back up PostgreSQL and record the current image IDs.
2. Build and test images in staging/local with the full gate.
3. Tag images with the release version and Git SHA.
4. Apply during a maintenance window: `docker compose up -d`.
5. Verify health, same-origin proxy, monitoring and a sandbox checkout.
6. Roll back to the previous image tags if readiness or functional checks fail.

Flyway migrations are forward-only. Do not attempt to reverse a migration by
editing applied migration files; restore a backup or add a reviewed corrective
migration.

## 9. Observability notes

Prometheus scrapes `backend:8080/actuator/prometheus` with
`X-Prometheus-Token`. The development token in
`observability/prometheus/prometheus.yml` must match
`PAYONCE_PROMETHEUS_TOKEN`. For a public deployment, update both values and keep
them out of source control (for example, generate the Prometheus configuration
from a secret at deploy time). Tempo receives OTLP HTTP traces from the backend
and mock processor. Grafana is provisioned with the existing dashboards. Tempo
runs without a persistent named volume (trace blocks are retained for the
container lifetime only), so restarting tempo clears previous traces.
Prometheus and Grafana use named volumes.

Telemetry is non-blocking for payments: if Tempo or Prometheus is unavailable,
checkout and reconciliation continue. On CPU-constrained Docker Desktop hosts,
backend cold start can take several minutes (Spring/Flyway/Hibernate startup);
the Compose healthcheck allows up to ten minutes before marking it unhealthy.
The Redis client timeout is 5 seconds so the rate limiter fails closed cleanly
when Redis is unavailable instead of timing out during a cold connection.

## 10. CI

`.github/workflows/ci.yml` defines:

- Java 21 tests against PostgreSQL `payonce_test` and Redis service containers.
- Python 3.12 mock-processor tests.
- Node 22 frontend build.
- Docker image build, Compose stack startup, smoke/security checks and Playwright
  E2E against the containerized frontend.

The workflow has **not** been executed on GitHub from this environment. Pushing
the branch and observing the hosted run is an owner action.

## 11. Troubleshooting

| Symptom | Check |
| --- | --- |
| Port bind failure | A host backend/Vite or another service is using `8080`/`5173`. Stop the conflicting process; do not kill unrelated applications. |
| `frontend` returns 502 for `/v1/` | `docker compose ps`, backend health, `docker compose logs backend frontend`. |
| Backend unhealthy | `docker compose logs backend`; PostgreSQL readiness; Flyway migration errors; missing required secret in deployment mode. |
| Prometheus target `up=0` | Token mismatch, backend not healthy, or Prometheus config not mounted. |
| Grafana login fails | `.env` credentials changed after container creation; recreate Grafana. |
| Rate limiting returns 429 | Expected protection. Wait for the retry window; do not disable rate limiting to make a test pass. |
| Tests fail with stale schema | Use the isolated test database `payonce_test`; do not point tests at the financial database. |

## 12. Known deployment limitations

- Single-host Compose is not highly available; there is no Kubernetes/Terraform
  or multi-zone failover in this project.
- TLS/HSTS is expected from an external reverse proxy; the frontend container
  itself serves HTTP.
- Development secrets are present as placeholders in tracked files for local
  reproducibility. They must be replaced before any public exposure.
- Image vulnerability and secret scanning tools are not installed in this
  environment, so no container CVE or secret-scan PASS is claimed.
- The processor is a mock; no real payment provider integration or PCI scope is
  implemented.

