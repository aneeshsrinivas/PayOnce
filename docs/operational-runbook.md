# PayOnce Operational Runbook

**Scope:** containerized sandbox stack on a single Docker host. PayOnce never
moves real money. Financial tables, reconciliation findings and volumes must never
be deleted or manually rewritten to make a check pass.

## 1. Service map and health

| Service | Container | Health check |
| --- | --- | --- |
| Frontend / reverse proxy | `payonce-frontend` | `http://localhost:5173/healthz`, `http://localhost:5173/v1/health` |
| Backend API | `payonce-backend` | `http://localhost:8080/v1/health` |
| Mock processor | `payonce-mock-processor` | `http://localhost:8090/health` |
| PostgreSQL | `payonce-postgres` | `docker exec payonce-postgres pg_isready -U payonce -d payonce` |
| Redis | `payonce-redis` | `docker exec payonce-redis redis-cli ping` |
| Prometheus (profile) | `payonce-prometheus` | `http://localhost:9090/-/healthy` |
| Tempo (profile) | `payonce-tempo` | `http://localhost:3200/ready` |
| Grafana (profile) | `payonce-grafana` | `http://localhost:3000/api/health` |

Useful commands:

```powershell
docker compose ps
docker compose --profile observability ps
docker compose logs --tail=200 backend
docker compose logs --tail=200 frontend mock-processor
docker stats --no-stream
```

## 2. Standard operating procedures

### Start / restart

```powershell
docker compose up -d --build
docker compose --profile observability up -d
```

A plain restart keeps named volumes and financial data:

```powershell
docker compose restart backend frontend mock-processor
```

`docker compose down -v` deletes named volumes. Do not run it on an environment
whose data must be preserved.

### Verify readiness before accepting work

```powershell
Invoke-RestMethod http://localhost:5173/v1/health
Invoke-RestMethod http://localhost:8080/v1/health
Invoke-RestMethod http://localhost:8090/health
```

### Back up before any upgrade

```powershell
New-Item -ItemType Directory -Force .\backups | Out-Null
docker exec payonce-postgres pg_dump -U payonce -d payonce -Fc -f /tmp/payonce.dump
docker cp payonce-postgres:/tmp/payonce.dump .\backups\payonce.dump
docker exec payonce-postgres rm -f /tmp/payonce.dump
```

### Inspect financial state without modifying it

```powershell
docker exec payonce-postgres psql -U payonce -d payonce -c `
  "SELECT status, COUNT(*) FROM financial_reconciliation_findings GROUP BY status ORDER BY status"

docker exec payonce-postgres psql -U payonce -d payonce -c `
  "SELECT classification, COUNT(*) FROM order_financial_summaries GROUP BY classification"
```

Findings are evidence. Review them; do not mass-resolve or delete them.

## 3. Incident playbooks

### PayOnceBackendDown / backend unhealthy

1. Check `docker compose ps` and `docker compose logs --tail=200 backend`.
2. Verify PostgreSQL: `pg_isready`; check disk space and Flyway startup errors.
3. Verify Redis: `redis-cli ping`; rate-limited login/register fail closed when
   Redis is unavailable, by design.
4. Confirm required deployment secrets are present if
   `PAYONCE_WEBHOOK_REQUIRE_EXPLICIT_SECRET=true`.
5. Restart the backend only: `docker compose restart backend`.
6. Re-check `/v1/health` and the frontend proxy `/v1/health`.

### PayOnceOutboxBacklogGrowing

1. Inspect pending/escalated outbox work:
   `SELECT status, COUNT(*) FROM outbox_tasks GROUP BY status`.
2. Check mock processor health and backend logs for processor timeouts.
3. Confirm no duplicate manual submissions; the outbox and transition engine are
   idempotent and must be allowed to recover.
4. Verify processor availability and let retries drain. Do not delete outbox rows
   to clear a backlog.

### Open reconciliation findings

1. Inspect findings and summaries:
   `SELECT classification, severity, status, COUNT(*) FROM financial_reconciliation_findings GROUP BY 1,2,3`.
2. Cross-check the mock ledger (`/ledger` on loopback) and
   `order_financial_summaries`.
3. Review `GET /v1/merchant/reconciliation/findings` with an authorized merchant
   or admin token.
4. Escalate unresolved financial discrepancies to the owner. Do not mutate
   historical findings or payment records.

### Duplicate collection or refund failure

1. Identify the order and duplicate attempt.
2. Confirm the refund task/outbox state and mock processor refund status.
3. Verify the financial summary is `CONSISTENT` after recovery.
4. If the processor is unavailable, wait for retry; do not issue a second manual
   refund with a new idempotency key.

### Telemetry outage

Payments continue because tracing export is non-blocking. Restart the profile:

```powershell
docker compose --profile observability up -d
```

Check the Prometheus target `up{job="payonce-backend"}` and Tempo `/ready`.

### Rate limiting / 429 responses

Rate limits are intentional (login/register/refresh fail closed). Wait for the
retry window and check the `Retry-After` header. Do not disable rate limiting,
spoof `X-Forwarded-For`, or weaken the trusted-proxy configuration to make a test
pass.

### Frontend 502 on `/v1/`

The frontend remains healthy while the backend is down and returns 502 for API
calls. Check backend health and container DNS:

```powershell
docker compose ps backend
docker compose exec frontend wget -q -O - http://backend:8080/v1/health
```

### Port already in use

A host backend, Vite server or another application may hold `8080`/`5173`.
Identify the listener with `Get-NetTCPConnection -LocalPort 8080 -State Listen`
and stop only the PayOnce process you own. Never kill unrelated applications.

## 4. Release and rollback

1. Back up PostgreSQL.
2. Build, test and run `scripts/verify-phase9.ps1`.
3. Record image IDs/tags.
4. Deploy with `docker compose up -d`.
5. Verify health, proxy, monitoring and a sandbox checkout.
6. On failure, roll back image tags and restore the pre-upgrade backup if a
   migration caused the problem.

## 5. Guardrails

- Never delete PostgreSQL, mock-ledger or observability volumes to fix a defect.
- Never resolve/delete reconciliation findings or rewrite financial summaries
  without owner review and an auditable corrective process.
- Never disable JWT, webhook HMAC verification, monitoring authentication or rate
  limiting in a deployment.
- Keep `8080`, `8090`, `5432`, `6379`, `9090`, `3000`, `3200` and `4318` off the
  public Internet; only the frontend should be reachable through a TLS proxy.
- Development secrets in `.env.example` and Compose defaults must be replaced
  before public exposure.
