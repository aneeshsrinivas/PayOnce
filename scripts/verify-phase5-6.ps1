$ErrorActionPreference = "Stop"
$RepoRoot = Resolve-Path (Join-Path $PSScriptRoot "..")
Set-Location $RepoRoot

Write-Host "=== PayOnce Phases 5 & 6 Acceptance Verification ==="

# 1. Java regression suite
Set-Location (Join-Path $RepoRoot "backend")
.\mvnw.cmd test
if ($LASTEXITCODE -ne 0) { throw "Java test suite failed" }

# 2. Python mock processor suite
Set-Location (Join-Path $RepoRoot "mock-processor")
python -m unittest test_processor.py
if ($LASTEXITCODE -ne 0) { throw "Python test suite failed" }

# 3. Frontend production build
Set-Location (Join-Path $RepoRoot "frontend")
npm run build
if ($LASTEXITCODE -ne 0) { throw "Frontend build failed" }

# 4. Infrastructure health
Set-Location $RepoRoot
docker exec payonce-postgres pg_isready -U payonce -d payonce
if ($LASTEXITCODE -ne 0) { throw "PostgreSQL not ready" }

$redisPong = docker exec payonce-redis redis-cli ping
if ($redisPong -notmatch "PONG") { throw "Redis not ready" }

Invoke-RestMethod -Uri "http://localhost:8090/health" | Out-Null
Invoke-RestMethod -Uri "http://localhost:8080/v1/health" | Out-Null
Invoke-RestMethod -Uri "http://localhost:8080/actuator/health" | Out-Null

# 5. Flyway V14 check
$v14 = docker exec payonce-postgres psql -U payonce -d payonce -t -A -c "SELECT COUNT(*) FROM flyway_schema_history WHERE version = '14' AND success = true;"
if ([int]$v14 -lt 1) { throw "Flyway V14 not applied on payonce" }

Write-Host "PASS: Phases 5 & 6 automated and runtime acceptance checks complete."
