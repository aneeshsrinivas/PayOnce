$ErrorActionPreference = "Stop"
$root = Split-Path -Parent $PSScriptRoot

$branch = (git -C $root branch --show-current).Trim()
$allowedBranches = @("feature/phase8-observability", "feature/phase9-deployment-readiness")
if ($allowedBranches -notcontains $branch) {
    Write-Error "Wrong branch '$branch'. Expected one of: $($allowedBranches -join ', ')."
    exit 1
}

try {
    $h = Invoke-RestMethod -Uri "http://localhost:8080/v1/health" -TimeoutSec 2
    $f = Invoke-RestMethod -Uri "http://localhost:5173/v1/health" -TimeoutSec 2
    if ($h.status -eq "UP" -and $f.status -eq "UP") {
        Write-Host "Reusing already-healthy containerized PayOnce stack (backend 8080, frontend 5173)."
        exit 0
    }
} catch {}

Write-Host "1. Building and starting the containerized PayOnce stack with observability..."
Push-Location $root
try {
    & docker compose --profile observability up -d --build
    if ($LASTEXITCODE -ne 0) { throw "docker compose up failed with exit code $LASTEXITCODE" }
} finally {
    Pop-Location
}

Write-Host "2. Waiting for backend, frontend, PostgreSQL, Redis, mock processor, Prometheus, Tempo and Grafana..."
$deadline = (Get-Date).AddMinutes(15)
$ready = $false
while ((Get-Date) -lt $deadline) {
    try {
        $backend = Invoke-RestMethod -Uri "http://localhost:8080/v1/health" -TimeoutSec 3
        $frontend = Invoke-RestMethod -Uri "http://localhost:5173/v1/health" -TimeoutSec 3
        $processor = Invoke-RestMethod -Uri "http://localhost:8090/health" -TimeoutSec 3
        $prom = Invoke-RestMethod -Uri "http://localhost:9090/-/healthy" -TimeoutSec 3
        $tempo = Invoke-RestMethod -Uri "http://localhost:3200/ready" -TimeoutSec 3
        $grafana = Invoke-RestMethod -Uri "http://localhost:3000/api/health" -TimeoutSec 3
        if ($backend.status -eq "UP" -and $frontend.status -eq "UP" -and $processor.status -eq "UP" `
                -and ([string]$prom -match "Healthy") -and ([string]$tempo -match "ready") -and $grafana.database -eq "ok") {
            $ready = $true
            break
        }
    } catch {}
    Start-Sleep -Seconds 3
}
if (-not $ready) {
    Push-Location $root
    try { & docker compose --profile observability ps } finally { Pop-Location }
    Write-Error "PayOnce stack failed to become healthy within 15 minutes. Inspect: docker compose --profile observability logs --tail=100"
    exit 1
}
Write-Host "PayOnce containerized stack is healthy (backend 8080, frontend 5173, observability profile active)."
exit 0
