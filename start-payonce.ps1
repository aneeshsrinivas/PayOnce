# PayOnce Reproducible Windows Startup Script
$ErrorActionPreference = "Stop"

Write-Host "1. Verifying Docker and starting PostgreSQL 16 + Mock Processor..."
docker compose up -d --build
docker exec payonce-postgres pg_isready -U payonce -d payonce

Write-Host "2. Checking ports 8080 and 5173 for stale PayOnce processes..."
foreach ($port in @(8080, 5173)) {
    $conns = Get-NetTCPConnection -LocalPort $port -State Listen -ErrorAction SilentlyContinue
    foreach ($c in $conns) {
        $proc = Get-CimInstance Win32_Process -Filter "ProcessId=$($c.OwningProcess)"
        if ($proc.CommandLine -match "PayOnceApplication|vite") {
            Write-Host "   Stopping stale PayOnce process PID $($c.OwningProcess) on port $port"
            Stop-Process -Id $c.OwningProcess -Force
        } else {
            throw "Port $port is occupied by non-PayOnce process PID $($c.OwningProcess): $($proc.Name)"
        }
    }
}

Write-Host "3. Starting Spring Boot Backend (port 8080)..."
Start-Process powershell -ArgumentList "-NoExit", "-Command", "cd backend; .\mvnw.cmd spring-boot:run"

Write-Host "4. Waiting for Backend /v1/health..."
$ready = $false
for ($i = 0; $i -lt 30; $i++) {
    try {
        $h = Invoke-RestMethod -Uri "http://localhost:8080/v1/health" -TimeoutSec 2
        if ($h.status -eq "UP") { $ready = $true; break }
    } catch {}
    Start-Sleep -Seconds 2
}
if (-not $ready) { throw "Backend failed to become ready on port 8080" }

Write-Host "5. Starting React Vite Frontend (port 5173)..."
Start-Process powershell -ArgumentList "-NoExit", "-Command", "cd frontend; npm run dev"
Write-Host "PayOnce is ready at http://localhost:5173"
