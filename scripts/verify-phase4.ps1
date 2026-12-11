param(
    [switch]$SkipBuild
)
$ErrorActionPreference = "Stop"
$Root = Split-Path -Parent $PSScriptRoot
Set-Location $Root

Write-Host "=== PayOnce Phase 4 Acceptance Verification ==="
if (-not $SkipBuild) {
    Push-Location "$Root\backend"
    & .\mvnw.cmd clean test
    if ($LASTEXITCODE -ne 0) { throw "Maven test failed with exit code $LASTEXITCODE" }
    Pop-Location

    & python -m unittest discover -s mock-processor -p "test_*.py" -v
    if ($LASTEXITCODE -ne 0) { throw "Python unittest failed with exit code $LASTEXITCODE" }

    Push-Location "$Root\frontend"
    & npm run build
    if ($LASTEXITCODE -ne 0) { throw "Frontend build failed with exit code $LASTEXITCODE" }
    Pop-Location
} else {
    Write-Host "SKIPPED: Build and unit/integration suites (-SkipBuild)"
}

& docker exec payonce-postgres pg_isready -U payonce -d payonce
if ($LASTEXITCODE -ne 0) { throw "PostgreSQL not ready" }

$v11 = & docker exec payonce-postgres psql -U payonce -d payonce -t -A -c "SELECT COUNT(*) FROM flyway_schema_history WHERE version = '11' AND success = true;"
if ($LASTEXITCODE -ne 0 -or $v11.Trim() -ne "1") { throw "Flyway V11 not applied to payonce" }

$tables = & docker exec payonce-postgres psql -U payonce -d payonce -t -A -c "SELECT COUNT(*) FROM information_schema.tables WHERE table_schema = 'public' AND table_name IN ('financial_reconciliation_findings','order_financial_summaries');"
if ($LASTEXITCODE -ne 0 -or $tables.Trim() -ne "2") { throw "Phase 4 reconciliation tables missing in payonce" }

& curl.exe -sf http://localhost:8090/health | Out-Null
if ($LASTEXITCODE -ne 0) { throw "Mock processor health check failed" }

& curl.exe -sf -H "X-Internal-Token: dev_internal_ledger_token_change_me" "http://localhost:8090/internal/ledger/payments?cursor=0&limit=5" | Out-Null
if ($LASTEXITCODE -ne 0) { throw "Mock processor discovery endpoint check failed" }

& curl.exe -sf http://localhost:8080/v1/health | Out-Null
if ($LASTEXITCODE -ne 0) { throw "Backend /v1/health check failed" }

& curl.exe -sf http://localhost:8080/actuator/health | Out-Null
if ($LASTEXITCODE -ne 0) { throw "Backend /actuator/health check failed" }

$falseConsistent = & docker exec payonce-postgres psql -U payonce -d payonce -t -A -c "SELECT COUNT(*) FROM order_financial_summaries s JOIN financial_reconciliation_findings f ON f.order_id = s.order_id WHERE s.classification = 'CONSISTENT' AND f.status IN ('OPEN','RECOVERING','MANUAL_REVIEW');"
if ($LASTEXITCODE -ne 0 -or $falseConsistent.Trim() -ne "0") { throw "Found $falseConsistent orders classified CONSISTENT with open findings" }

Write-Host "PASS: Phase 4 automated and runtime acceptance checks complete."
