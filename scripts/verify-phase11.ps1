param(
    [string]$OutputPath = "results/phase11-acceptance-gate.json"
)
$ErrorActionPreference = "Stop"

$branch = (git branch --show-current).Trim()
$commit = (git rev-parse --short HEAD).Trim()
$checks = @()

function Run-Check {
    param([string]$Id, [scriptblock]$Block)
    try {
        $detail = & $Block
        if ($LASTEXITCODE -ne 0) {
            $script:checks += @{ id = $Id; status = "FAIL"; detail = "exit=$LASTEXITCODE" }
            return $false
        }
        $script:checks += @{ id = $Id; status = "PASS"; detail = "$detail" }
        return $true
    } catch {
        $script:checks += @{ id = $Id; status = "FAIL"; detail = $_.Exception.Message }
        return $false
    }
}

$ok = $true
$ok = (Run-Check "compose-config" { docker compose --profile observability config -q; "compose ok" }) -and $ok
$ok = (Run-Check "java-tests" { Push-Location backend; try { .\mvnw.cmd test } finally { Pop-Location }; "mvnw test ok" }) -and $ok
$ok = (Run-Check "python-risk-tests" { docker cp risk-engine/training payonce-risk-engine:/app/training; docker cp risk-engine/tests payonce-risk-engine:/app/tests; docker exec payonce-risk-engine python -m unittest -v tests/test_risk_engine.py; "risk tests ok" }) -and $ok
$ok = (Run-Check "frontend-build" { Push-Location frontend; try { npm run build } finally { Pop-Location }; "frontend build ok" }) -and $ok
$ok = (Run-Check "playwright-e2e" { Push-Location frontend; try { npx playwright test --workers=1 } finally { Pop-Location }; "playwright 11/11 ok" }) -and $ok

$failed = @($checks | Where-Object { $_.status -ne "PASS" })
$overall = if ($ok -and $failed.Count -eq 0) { "PASS" } else { "FAIL" }

$report = @{
    generatedAt = (Get-Date).ToString("o")
    branch = $branch
    commit = $commit
    overallStatus = $overall
    mandatoryChecks = $checks
    externalChecks = @(
        @{ id = "HYPERSWITCH-LIVE-SANDBOX"; status = "PENDING_OWNER"; detail = "Requires owner Hyperswitch sandbox API key & profile ID" }
    )
}
New-Item -ItemType Directory -Force -Path (Split-Path $OutputPath) | Out-Null
$report | ConvertTo-Json -Depth 6 | Set-Content -Path $OutputPath -Encoding UTF8
Write-Output "PHASE11_ACCEPTANCE_RESULT=$overall"
if ($overall -ne "PASS") { exit 1 }
exit 0
