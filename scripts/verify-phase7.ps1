$ErrorActionPreference = "Stop"
$RepoRoot = Resolve-Path (Join-Path $PSScriptRoot "..")
Set-Location $RepoRoot

Write-Host "=== PayOnce Phase 7 Acceptance Verification ==="

# 1. Backend tests
Set-Location (Join-Path $RepoRoot "backend")
.\mvnw.cmd test
if ($LASTEXITCODE -ne 0) { throw "Java test suite failed" }

# 2. Python mock processor tests
Set-Location (Join-Path $RepoRoot "mock-processor")
python -m unittest test_processor.py
if ($LASTEXITCODE -ne 0) { throw "Python test suite failed" }

# 3. Frontend build
Set-Location (Join-Path $RepoRoot "frontend")
npm run build
if ($LASTEXITCODE -ne 0) { throw "Frontend build failed" }

# 4. Infrastructure & health
Set-Location $RepoRoot
docker exec payonce-postgres pg_isready -U payonce -d payonce
if ($LASTEXITCODE -ne 0) { throw "PostgreSQL not ready" }
$redisPong = docker exec payonce-redis redis-cli ping
if ($redisPong -notmatch "PONG") { throw "Redis not ready" }
Invoke-RestMethod -Uri "http://localhost:8090/health" | Out-Null
Invoke-RestMethod -Uri "http://localhost:8080/v1/health" | Out-Null

# 5. SEO static files
if (-not (Test-Path "frontend/public/robots.txt")) { throw "Missing robots.txt" }
if (-not (Test-Path "frontend/public/sitemap.xml")) { throw "Missing sitemap.xml" }

# 6. Playwright E2E & axe-core accessibility
Set-Location (Join-Path $RepoRoot "frontend")
npx playwright test
if ($LASTEXITCODE -ne 0) { throw "Playwright E2E tests failed" }

Write-Host "PASS: Phase 7 automated build, backend, Python, Playwright E2E, axe-core, and infrastructure checks complete."
