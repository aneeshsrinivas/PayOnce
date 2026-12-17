$ErrorActionPreference = "Stop"
$root = Split-Path -Parent $PSScriptRoot

Write-Host "=== 1. Java Backend Test Suite ==="
Push-Location "$root\backend"
& .\mvnw.cmd test
if ($LASTEXITCODE -ne 0) { Pop-Location; exit $LASTEXITCODE }
Pop-Location

Write-Host "=== 2. Python Mock Processor Test Suite ==="
Push-Location "$root\mock-processor"
python -m unittest test_processor.py
if ($LASTEXITCODE -ne 0) { Pop-Location; exit $LASTEXITCODE }
Pop-Location

Write-Host "=== 3. Frontend Production Build ==="
Push-Location "$root\frontend"
npm run build
if ($LASTEXITCODE -ne 0) { Pop-Location; exit $LASTEXITCODE }

Write-Host "=== 4. Playwright E2E Suite ==="
npx playwright test
if ($LASTEXITCODE -ne 0) { Pop-Location; exit $LASTEXITCODE }
Pop-Location

Write-Host "=== 5. Live Service & Observability Health ==="
Invoke-RestMethod -Uri "http://localhost:8080/v1/health" | Out-Null
Invoke-RestMethod -Uri "http://localhost:8090/health" | Out-Null
Invoke-RestMethod -Uri "http://localhost:9090/-/healthy" | Out-Null
Invoke-RestMethod -Uri "http://localhost:3000/api/health" | Out-Null
$tempoReady = $false
for ($i = 0; $i -lt 15; $i++) {
    try {
        $tr = Invoke-RestMethod -Uri "http://localhost:3200/ready" -TimeoutSec 3
        if ($tr -match "ready") { $tempoReady = $true; break }
    } catch {}
    Start-Sleep -Seconds 2
}
if (-not $tempoReady) {
    Write-Error "Tempo did not become ready within 30s"
    exit 1
}

Write-Host "=== 6. Phase 8 Controlled Experiments ==="
& powershell -ExecutionPolicy Bypass -File "$PSScriptRoot\run-phase8-experiments.ps1"
if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }

Write-Host "=== Phase 8 Verification Gate PASSED ==="
exit 0
