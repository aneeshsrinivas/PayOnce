$ErrorActionPreference = "Stop"
$root = Split-Path -Parent $PSScriptRoot

Write-Host "1. Starting Docker Compose observability stack..."
docker compose --profile observability up -d | Out-Null

Write-Host "2. Waiting for PostgreSQL and Redis..."
for ($i = 0; $i -lt 150; $i++) {
    $pg = docker exec payonce-postgres pg_isready -U payonce 2>$null
    $rd = docker exec payonce-redis redis-cli ping 2>$null
    if ($LASTEXITCODE -eq 0 -and $rd -match "PONG") { break }
    Start-Sleep -Seconds 1
}

Write-Host "3. Checking mock-processor, Grafana, and Tempo..."
Invoke-RestMethod -Uri "http://localhost:8090/health" | Out-Null
Invoke-RestMethod -Uri "http://localhost:3000/api/health" | Out-Null
Invoke-RestMethod -Uri "http://localhost:3200/ready" | Out-Null

Write-Host "4. Stopping any existing PayOnce backend on 8080..."
$conn = Get-NetTCPConnection -LocalPort 8080 -State Listen -ErrorAction SilentlyContinue
if ($conn) {
    $proc = Get-CimInstance Win32_Process -Filter "ProcessId = $($conn.OwningProcess)"
    if ($proc.CommandLine -match "payonce|PayOnceApplication") {
        Stop-Process -Id $proc.ProcessId -Force
        Start-Sleep -Seconds 2
    }
}

Write-Host "5. Starting PayOnce backend JAR..."
if (-not $env:OTEL_EXPORTER_OTLP_ENDPOINT) { $env:OTEL_EXPORTER_OTLP_ENDPOINT = "http://localhost:4318/v1/traces" }
if (-not $env:PAYONCE_PROMETHEUS_TOKEN) { $env:PAYONCE_PROMETHEUS_TOKEN = "dev-prometheus-scrape-token-change-me" }
$env:REDIS_HOST = "127.0.0.1"
$env:REDIS_PORT = "6379"
$env:SPRING_DATA_REDIS_HOST = "127.0.0.1"
$env:SPRING_DATA_REDIS_PORT = "6379"
$jarPath = "$root\backend\target\payonce-backend-0.1.0-SNAPSHOT.jar"
$p = Start-Process -FilePath "java" -ArgumentList "-jar", $jarPath -PassThru -WindowStyle Hidden
Write-Host "Started PayOnce backend PID=$($p.Id)"

for ($i = 0; $i -lt 150; $i++) {
    try {
        $h = Invoke-RestMethod -Uri "http://localhost:8080/v1/health" -TimeoutSec 2
        if ($h.status -eq "UP") {
            Write-Host "Backend UP (PID=$($p.Id))"
            exit 0
        }
    } catch {}
    Start-Sleep -Seconds 2
}
Write-Error "Backend failed to become ready on 8080"
exit 1
