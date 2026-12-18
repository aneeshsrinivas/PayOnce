# PayOnce reproducible Windows startup (fully containerized core stack).
$ErrorActionPreference = "Stop"
$root = Split-Path -Parent $MyInvocation.MyCommand.Path
Push-Location $root
try {
    Write-Host "1. Building and starting PostgreSQL, Redis, mock processor, backend and frontend..."
    & docker compose up -d --build
    if ($LASTEXITCODE -ne 0) { throw "docker compose up failed with exit code $LASTEXITCODE" }

    Write-Host "2. Waiting for the containerized stack to become healthy..."
    $deadline = (Get-Date).AddMinutes(15)
    $ready = $false
    while ((Get-Date) -lt $deadline) {
        try {
            $backend = Invoke-RestMethod -Uri "http://localhost:8080/v1/health" -TimeoutSec 3
            $frontend = Invoke-RestMethod -Uri "http://localhost:5173/v1/health" -TimeoutSec 3
            $processor = Invoke-RestMethod -Uri "http://localhost:8090/health" -TimeoutSec 3
            if ($backend.status -eq "UP" -and $frontend.status -eq "UP" -and $processor.status -eq "UP") {
                $ready = $true
                break
            }
        } catch {}
        Start-Sleep -Seconds 3
    }
    if (-not $ready) {
        & docker compose ps
        throw "PayOnce did not become healthy within 15 minutes. Inspect: docker compose logs --tail=100"
    }

    Write-Host "3. PayOnce is ready at http://localhost:5173"
    Write-Host "   Backend API: http://localhost:8080/v1/health"
    Write-Host "   Mock processor: http://localhost:8090/health"
    Write-Host "   Optional observability: docker compose --profile observability up -d"
} finally {
    Pop-Location
}
