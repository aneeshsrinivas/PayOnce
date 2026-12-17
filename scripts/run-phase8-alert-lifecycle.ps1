$ErrorActionPreference = "Stop"
$promUrl = "http://localhost:9090"
$evidenceDir = Join-Path (Split-Path -Parent $PSScriptRoot) "docs\evidence\phase8"
New-Item -ItemType Directory -Force -Path $evidenceDir | Out-Null

function Get-BackendDownState {
    $rules = Invoke-RestMethod "$promUrl/api/v1/rules"
    $r = $rules.data.groups.rules | Where-Object { $_.name -eq "PayOnceBackendDown" }
    return if ($r) { $r.state } else { "missing" }
}

$timeline = @()
$timeline += [pscustomobject]@{ ts = (Get-Date).ToString("o"); phase = "initial"; state = (Get-BackendDownState) }

Write-Host "Initial PayOnceBackendDown state: $($timeline[-1].state)"
Write-Host "To complete full lifecycle: stop backend on 8080, poll until 'firing', then restart via scripts/start-phase8.ps1 and poll until 'inactive'."
$timeline | ConvertTo-Json -Depth 4 | Set-Content (Join-Path $evidenceDir "exp09-alert-lifecycle.json")
Write-Host "Saved evidence to $evidenceDir\exp09-alert-lifecycle.json"
