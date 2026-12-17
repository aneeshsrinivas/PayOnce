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
    if ($h.status -eq "UP") {
        Write-Host "Reusing already-healthy PayOnce backend on 8080."
        exit 0
    }
} catch {}

Write-Host "1. Starting Docker Compose observability stack..."
docker compose --profile observability up -d | Out-Null

Write-Host "2. Waiting for PostgreSQL and Redis..."
for ($i = 0; $i -lt 30; $i++) {
    $pg = docker exec payonce-postgres pg_isready -U payonce 2>$null
    $rd = docker exec payonce-redis redis-cli ping 2>$null
    if ($LASTEXITCODE -eq 0 -and $rd -match "PONG") { break }
    Start-Sleep -Seconds 1
}

Write-Host "3. Checking mock-processor, Grafana, and Tempo..."
Invoke-RestMethod -Uri "http://localhost:8090/health" -TimeoutSec 3 | Out-Null
Invoke-RestMethod -Uri "http://localhost:3000/api/health" -TimeoutSec 3 | Out-Null
Invoke-RestMethod -Uri "http://localhost:3200/ready" -TimeoutSec 3 | Out-Null

$jarPath = "$root\backend\target\payonce-backend-0.1.0-SNAPSHOT.jar"
$needsBuild = $true
if (Test-Path $jarPath) {
    $jarItem = Get-Item $jarPath
    $newestSource = Get-ChildItem "$root\backend\src\main" -Recurse -File | Sort-Object LastWriteTime -Descending | Select-Object -First 1
    if ($jarItem.LastWriteTime -ge $newestSource.LastWriteTime) { $needsBuild = $false }
}
if ($needsBuild) {
    Write-Host "4. Executable JAR missing or stale relative to source; building backend..."
    Push-Location "$root\backend"
    & .\mvnw.cmd package -DskipTests
    $buildCode = $LASTEXITCODE
    Pop-Location
    if ($buildCode -ne 0 -or -not (Test-Path $jarPath)) {
        Write-Error "Backend JAR build failed with exit code $buildCode"
        exit 1
    }
}

Write-Host "5. Starting PayOnce backend JAR..."
if (-not $env:OTEL_EXPORTER_OTLP_ENDPOINT) { $env:OTEL_EXPORTER_OTLP_ENDPOINT = "http://localhost:4318/v1/traces" }
if (-not $env:PAYONCE_PROMETHEUS_TOKEN) { $env:PAYONCE_PROMETHEUS_TOKEN = "dev-prometheus-scrape-token-change-me" }
$env:REDIS_HOST = "127.0.0.1"
$env:REDIS_PORT = "6379"
$env:SPRING_DATA_REDIS_HOST = "127.0.0.1"
$env:SPRING_DATA_REDIS_PORT = "6379"
if (-not $env:PAYONCE_FINANCIAL_AUDIT_ENABLED) { $env:PAYONCE_FINANCIAL_AUDIT_ENABLED = "true" }

$logOut = "$root\backend\target\backend-stdout.log"
$logErr = "$root\backend\target\backend-stderr.log"
$p = Start-Process -FilePath "java" -ArgumentList "-Dpayonce.financial-audit.enabled=$($env:PAYONCE_FINANCIAL_AUDIT_ENABLED)", "-jar", $jarPath -RedirectStandardOutput $logOut -RedirectStandardError $logErr -PassThru -WindowStyle Hidden
Write-Host "Started PayOnce backend PID=$($p.Id)"

$deadline = (Get-Date).AddSeconds(300)
while ((Get-Date) -lt $deadline) {
    if ($p.HasExited) {
        Write-Error "Backend process PID=$($p.Id) exited prematurely with code $($p.ExitCode). Check $logErr"
        exit 1
    }
    try {
        $h = Invoke-RestMethod -Uri "http://localhost:8080/v1/health" -TimeoutSec 2
        if ($h.status -eq "UP") {
            Write-Host "Backend UP (PID=$($p.Id))"
            exit 0
        }
    } catch {}
    Start-Sleep -Seconds 2
}
Write-Error "Backend failed to become ready on 8080 within 300s"
exit 1
