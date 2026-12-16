$ErrorActionPreference = "Stop"
$RepoRoot = Resolve-Path (Join-Path $PSScriptRoot "..")
Set-Location $RepoRoot

Write-Host "=== PayOnce Phase 8 Observability Acceptance Verification ==="

# 1. Validate Docker Compose
docker compose --profile observability config | Out-Null
if ($LASTEXITCODE -ne 0) { throw "Docker Compose observability config invalid" }

# 2. Java regression suite (includes Phase8ObservabilityIntegrationTest)
Set-Location (Join-Path $RepoRoot "backend")
.\mvnw.cmd test
if ($LASTEXITCODE -ne 0) { throw "Java test suite failed" }

# 3. Python mock processor suite
Set-Location (Join-Path $RepoRoot "mock-processor")
python -m unittest test_processor.py
if ($LASTEXITCODE -ne 0) { throw "Python test suite failed" }

# 4. Frontend production build
Set-Location (Join-Path $RepoRoot "frontend")
npm run build
if ($LASTEXITCODE -ne 0) { throw "Frontend build failed" }

# 5. Live observability stack checks
Set-Location $RepoRoot
try {
    Invoke-WebRequest -Uri "http://localhost:8080/actuator/prometheus" -UseBasicParsing | Out-Null
    throw "Anonymous /actuator/prometheus should have been rejected"
} catch {
    if ($_.Exception.Response.StatusCode.value__ -ne 401) { throw "Expected 401 on anonymous /actuator/prometheus" }
}
$prom = Invoke-RestMethod -Uri "http://localhost:8080/actuator/prometheus" -Headers @{ "X-Prometheus-Token" = "dev-prometheus-scrape-token" }
if ($prom -notmatch "http_server_requests_seconds_count") { throw "Spring Boot /actuator/prometheus missing metrics" }

$targets = Invoke-RestMethod -Uri "http://localhost:9090/api/v1/targets"
if ($targets.status -ne "success") { throw "Prometheus targets API failed" }
$activeTarget = $targets.data.activeTargets | Where-Object { $_.labels.job -eq "payonce-backend" }
if (-not $activeTarget -or $activeTarget.health -ne "up") { throw "payonce-backend Prometheus target is not UP" }

$graf = Invoke-RestMethod -Uri "http://localhost:3000/api/health"
if ($graf.database -ne "ok") { throw "Grafana not healthy" }
$grafAuth = [Convert]::ToBase64String([Text.Encoding]::ASCII.GetBytes("admin:payonce_dev_grafana"))
$dashboards = Invoke-RestMethod -Uri "http://localhost:3000/api/search?query=PayOnce" -Headers @{ Authorization = "Basic $grafAuth" }
if ($dashboards.Count -lt 4) { throw "Expected 4 provisioned PayOnce Grafana dashboards, found $($dashboards.Count)" }

$tempo = Invoke-WebRequest -Uri "http://localhost:3200/ready" -UseBasicParsing
if ($tempo.StatusCode -ne 200) { throw "Tempo not ready" }

# 6. Playwright E2E
Set-Location (Join-Path $RepoRoot "frontend")
npx playwright test
if ($LASTEXITCODE -ne 0) { throw "Playwright E2E tests failed" }

Write-Host "PASS: Phase 8 observability, monitoring, Java, Python, Frontend, and Playwright checks complete."
