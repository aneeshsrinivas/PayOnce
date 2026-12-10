# PayOnce Reproducible Windows Startup Script
$ErrorActionPreference = "Stop"

Write-Host "1. Starting PostgreSQL 16 and Mock Processor (SQLite)..."
docker compose up -d --build

Write-Host "2. Waiting for PostgreSQL..."
Start-Sleep -Seconds 3
docker exec payonce-postgres pg_isready -U payonce -d payonce

Write-Host "3. Starting Spring Boot Backend (port 8080)..."
Start-Process powershell -ArgumentList "-NoExit", "-Command", "cd backend; .\mvnw.cmd spring-boot:run"

Write-Host "4. Starting React Vite Frontend (port 5173)..."
Start-Process powershell -ArgumentList "-NoExit", "-Command", "cd frontend; npm run dev"

Write-Host "PayOnce services launched. Open http://localhost:5173 in your browser."
