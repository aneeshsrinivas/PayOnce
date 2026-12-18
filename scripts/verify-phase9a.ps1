param(
    [switch]$SelfTest,
    [string]$EvaluateResultsFile = "",
    [string]$OutputFile = ""
)

$ErrorActionPreference = "Stop"
$repoRoot = Split-Path -Parent $PSScriptRoot
if (-not $OutputFile) { $OutputFile = Join-Path $repoRoot "results\phase9a-acceptance-gate.json" }

$mandatoryCheckIds = @(
    "java-tests",
    "python-tests",
    "frontend-build",
    "compose-config",
    "prometheus-config",
    "prometheus-rules",
    "postgres-readiness",
    "redis-readiness",
    "mock-processor-readiness",
    "backend-readiness",
    "prometheus-readiness",
    "tempo-readiness",
    "grafana-readiness",
    "frontend-readiness",
    "backend-runtime-freshness",
    "mock-processor-runtime-freshness",
    "playwright-e2e",
    "phase8-live-experiments"
)
$readinessCheckIds = @(
    "postgres-readiness",
    "redis-readiness",
    "mock-processor-readiness",
    "backend-readiness",
    "prometheus-readiness",
    "tempo-readiness",
    "grafana-readiness",
    "frontend-readiness",
    "backend-runtime-freshness",
    "mock-processor-runtime-freshness"
)
# Minimum test counts guard against silent test-discovery regressions (e.g. P9A-01).
$minimumJavaTests = 70
$minimumPythonTests = 13
$minimumPlaywrightTests = 9
$minimumLiveExperiments = 7

$script:gateResults = @()

function Add-GateResult {
    param(
        [string]$Id,
        [string]$Kind,
        [bool]$Mandatory,
        [string]$Status,
        [string]$Detail
    )
    $script:gateResults += [pscustomobject]@{
        id = $Id
        kind = $Kind
        mandatory = $Mandatory
        status = $Status
        detail = $Detail
    }
}

function Get-TailText {
    param([string]$Text, [int]$MaxChars = 1800)
    if (-not $Text) { return "" }
    $lines = @($Text -split "`r?`n" | Where-Object { $_.Trim() -ne "" })
    $tail = ($lines | Select-Object -Last 10) -join " | "
    if ($tail.Length -gt $MaxChars) {
        $tail = $tail.Substring($tail.Length - $MaxChars)
    }
    return $tail
}

function Invoke-BoundedCommand {
    param(
        [string]$Name,
        [string]$ScriptBody,
        [int]$TimeoutSeconds
    )
    $tmp = Join-Path ([System.IO.Path]::GetTempPath()) ("payonce-gate-" + [guid]::NewGuid().ToString("N"))
    New-Item -ItemType Directory -Path $tmp -Force | Out-Null
    $runPath = Join-Path $tmp "run.ps1"
    $outPath = Join-Path $tmp "stdout.log"
    $errPath = Join-Path $tmp "stderr.log"
    Set-Content -Path $runPath -Value $ScriptBody -Encoding UTF8

    $proc = Start-Process -FilePath "powershell.exe" `
        -ArgumentList @("-NoProfile", "-ExecutionPolicy", "Bypass", "-File", "`"$runPath`"") `
        -PassThru -WindowStyle Hidden -RedirectStandardOutput $outPath -RedirectStandardError $errPath
    $null = $proc.Handle
    $finished = $proc.WaitForExit($TimeoutSeconds * 1000)
    $timedOut = $false
    if (-not $finished) {
        $timedOut = $true
        try { & taskkill.exe /PID $proc.Id /T /F *> $null } catch {}
        try { [void]$proc.WaitForExit(5000) } catch {}
    } else {
        try { $proc.WaitForExit() } catch {}
    }
    $exitCode = $null
    try {
        $proc.Refresh()
        if ($proc.HasExited) { $exitCode = $proc.ExitCode }
    } catch {}

    $stdout = ""
    $stderr = ""
    if (Test-Path $outPath) { $stdout = [string](Get-Content -Path $outPath -Raw -ErrorAction SilentlyContinue) }
    if (Test-Path $errPath) { $stderr = [string](Get-Content -Path $errPath -Raw -ErrorAction SilentlyContinue) }
    $combined = (($stdout + "`n" + $stderr).Trim())
    Remove-Item -Path $tmp -Recurse -Force -ErrorAction SilentlyContinue

    return [pscustomobject]@{
        ExitCode = $(if ($timedOut) { -1 } else { $exitCode })
        TimedOut = $timedOut
        Output = $combined
    }
}

function Invoke-CommandCheck {
    param(
        [string]$Id,
        [string]$ScriptBody,
        [int]$TimeoutSeconds,
        [scriptblock]$Evaluate
    )
    try {
        $r = Invoke-BoundedCommand -Name $Id -ScriptBody $ScriptBody -TimeoutSeconds $TimeoutSeconds
        $outcome = & $Evaluate $r
        Add-GateResult -Id $Id -Kind "CURRENT_EXECUTION" -Mandatory $true -Status $outcome.Status -Detail $outcome.Detail
    } catch {
        Add-GateResult -Id $Id -Kind "CURRENT_EXECUTION" -Mandatory $true -Status "FAIL" -Detail ("gate execution error: " + $_.Exception.Message)
    }
}

function Invoke-ReadinessCheck {
    param(
        [string]$Id,
        [scriptblock]$Check,
        [int]$Attempts = 15,
        [int]$DelaySeconds = 2
    )
    $lastDetail = "not checked"
    for ($i = 0; $i -lt $Attempts; $i++) {
        try {
            $res = & $Check
            if ($res.Ok) {
                Add-GateResult -Id $Id -Kind "READINESS" -Mandatory $true -Status "PASS" -Detail $res.Detail
                return
            }
            $lastDetail = $res.Detail
        } catch {
            $lastDetail = $_.Exception.Message
        }
        if ($i -lt ($Attempts - 1)) { Start-Sleep -Seconds $DelaySeconds }
    }
    Add-GateResult -Id $Id -Kind "READINESS" -Mandatory $true -Status "FAIL" -Detail $lastDetail
}

function Get-GateEvaluation {
    param(
        [object[]]$Results,
        [string[]]$MandatoryIds
    )
    $normalized = @()
    foreach ($r in @($Results)) {
        if ($null -eq $r) { continue }
        $id = [string]$r.id
        $statusRaw = ""
        if ($r.PSObject.Properties.Name -contains "status" -and $null -ne $r.status) {
            $statusRaw = [string]$r.status
        }
        $status = $statusRaw.ToUpperInvariant()
        $validStatuses = @("PASS", "FAIL", "NOT TESTED")
        if ($validStatuses -notcontains $status) {
            $status = "FAIL"
        }
        $kind = ""
        if ($r.PSObject.Properties.Name -contains "kind") { $kind = [string]$r.kind }
        $mandatory = $true
        if ($r.PSObject.Properties.Name -contains "mandatory") { $mandatory = [bool]$r.mandatory }
        $detail = ""
        if ($r.PSObject.Properties.Name -contains "detail") { $detail = [string]$r.detail }
        $normalized += [pscustomobject]@{
            id = $id
            kind = $kind
            mandatory = $mandatory
            status = $status
            detail = $detail
        }
    }

    $byId = @{}
    foreach ($n in $normalized) {
        if (-not $byId.ContainsKey($n.id)) { $byId[$n.id] = $n }
    }

    $missing = @()
    $failed = @()
    $notTested = @()
    foreach ($id in $MandatoryIds) {
        if (-not $byId.ContainsKey($id)) {
            $missing += $id
            $notTested += $id
        } else {
            $status = $byId[$id].status
            if ($status -eq "FAIL") { $failed += $id }
            if ($status -eq "NOT TESTED") { $notTested += $id }
        }
    }

    $failed = @($failed | Select-Object -Unique)
    $notTested = @($notTested | Select-Object -Unique)
    $missing = @($missing | Select-Object -Unique)

    $overall = "PASS"
    if ($missing.Count -gt 0 -or $failed.Count -gt 0 -or $notTested.Count -gt 0) { $overall = "FAIL" }

    return [pscustomobject]@{
        OverallStatus = $overall
        Results = $normalized
        MissingMandatory = $missing
        FailedMandatory = $failed
        NotTestedMandatory = $notTested
    }
}

function Write-GateEvaluationOutput {
    param([object]$Evaluation)
    Write-Host "=== Acceptance Gate Results ==="
    $Evaluation.Results | Select-Object id, kind, mandatory, status, detail | Format-Table -AutoSize -Wrap
    if ($Evaluation.MissingMandatory.Count -gt 0) {
        Write-Host ("MISSING MANDATORY CHECKS: " + ($Evaluation.MissingMandatory -join ", "))
    }
    if ($Evaluation.FailedMandatory.Count -gt 0) {
        Write-Host ("FAILED MANDATORY CHECKS: " + ($Evaluation.FailedMandatory -join ", "))
    }
    if ($Evaluation.NotTestedMandatory.Count -gt 0) {
        Write-Host ("NOT TESTED MANDATORY CHECKS: " + ($Evaluation.NotTestedMandatory -join ", "))
    }
    Write-Host "ACCEPTANCE_GATE_RESULT=$($Evaluation.OverallStatus)"
}

function New-SyntheticPassResults {
    $items = @()
    foreach ($id in $mandatoryCheckIds) {
        $items += [pscustomobject]@{
            id = $id
            kind = "SELF_TEST"
            mandatory = $true
            status = "PASS"
            detail = "synthetic control"
        }
    }
    return $items
}

function Invoke-SelfTest {
    $allPass = @(New-SyntheticPassResults)
    $failedControl = @()
    foreach ($item in $allPass) {
        if ($item.id -eq "java-tests") {
            $failedControl += [pscustomobject]@{ id = $item.id; kind = $item.kind; mandatory = $true; status = "FAIL"; detail = "controlled failure" }
        } else {
            $failedControl += [pscustomobject]@{ id = $item.id; kind = $item.kind; mandatory = $true; status = "PASS"; detail = $item.detail }
        }
    }
    $missingControl = @($allPass | Where-Object { $_.id -ne "python-tests" })
    $notTestedControl = @()
    foreach ($item in $allPass) {
        if ($item.id -eq "playwright-e2e") {
            $notTestedControl += [pscustomobject]@{ id = $item.id; kind = $item.kind; mandatory = $true; status = "NOT TESTED"; detail = "controlled not tested" }
        } else {
            $notTestedControl += [pscustomobject]@{ id = $item.id; kind = $item.kind; mandatory = $true; status = "PASS"; detail = $item.detail }
        }
    }

    $cases = @(
        [pscustomobject]@{ Name = "all-pass"; Expected = "PASS"; Results = $allPass },
        [pscustomobject]@{ Name = "controlled-failed-mandatory"; Expected = "FAIL"; Results = $failedControl },
        [pscustomobject]@{ Name = "controlled-missing-mandatory"; Expected = "FAIL"; Results = $missingControl },
        [pscustomobject]@{ Name = "controlled-not-tested-mandatory"; Expected = "FAIL"; Results = $notTestedControl }
    )

    $failures = 0
    foreach ($case in $cases) {
        $eval = Get-GateEvaluation -Results $case.Results -MandatoryIds $mandatoryCheckIds
        $ok = ($eval.OverallStatus -eq $case.Expected)
        Write-Host ("SELF_TEST case={0} expected={1} actual={2} missing=[{3}] failed=[{4}] notTested=[{5}] -> {6}" -f `
            $case.Name, $case.Expected, $eval.OverallStatus, ($eval.MissingMandatory -join ","), `
            ($eval.FailedMandatory -join ","), ($eval.NotTestedMandatory -join ","), $(if ($ok) { "OK" } else { "WRONG" }))
        if (-not $ok) { $failures++ }
    }
    if ($failures -gt 0) {
        Write-Host "SELF_TEST_RESULT=FAIL"
        exit 1
    }
    Write-Host "SELF_TEST_RESULT=PASS"
    exit 0
}

if ($SelfTest) {
    Invoke-SelfTest
}

if ($EvaluateResultsFile) {
    if (-not (Test-Path $EvaluateResultsFile)) {
        Write-Error "Results file not found: $EvaluateResultsFile"
        exit 1
    }
    $raw = Get-Content -Path $EvaluateResultsFile -Raw
    $parsed = $raw | ConvertFrom-Json
    $results = @()
    if ($parsed.PSObject.Properties.Name -contains "results") {
        $results = @($parsed.results)
    } else {
        $results = @($parsed)
    }
    $eval = Get-GateEvaluation -Results $results -MandatoryIds $mandatoryCheckIds
    Write-GateEvaluationOutput -Evaluation $eval
    if ($eval.OverallStatus -eq "PASS") { exit 0 }
    exit 1
}

Write-Host "=== Phase 9A Acceptance Gate (branch: $((& git -C $repoRoot rev-parse --abbrev-ref HEAD).Trim()), commit: $((& git -C $repoRoot rev-parse --short HEAD).Trim())) ==="

# 1. Static/unit/build checks (current executions, bounded timeouts)
$javaBody = @'
$ErrorActionPreference = 'Continue'
Set-Location '__REPO_ROOT__\backend'
& .\mvnw.cmd test
exit $LASTEXITCODE
'@.Replace("__REPO_ROOT__", $repoRoot)

Invoke-CommandCheck -Id "java-tests" -ScriptBody $javaBody -TimeoutSeconds 1800 -Evaluate {
    param($r)
    if ($r.TimedOut) { return [pscustomobject]@{ Status = "FAIL"; Detail = "Timed out after 1800s" } }
    $summaryMatches = [regex]::Matches($r.Output, 'Tests run:\s*(\d+),\s*Failures:\s*(\d+),\s*Errors:\s*(\d+),\s*Skipped:\s*(\d+)')
    if ($summaryMatches.Count -eq 0) {
        return [pscustomobject]@{ Status = "FAIL"; Detail = "exit=$($r.ExitCode); no Surefire summary found; " + (Get-TailText $r.Output) }
    }
    $m = $summaryMatches[$summaryMatches.Count - 1]
    $run = [int]$m.Groups[1].Value
    $failures = [int]$m.Groups[2].Value
    $errors = [int]$m.Groups[3].Value
    $skipped = [int]$m.Groups[4].Value
    $detail = "exit=$($r.ExitCode); Tests run=$run Failures=$failures Errors=$errors Skipped=$skipped"
    $ok = ($r.ExitCode -eq 0 -and $failures -eq 0 -and $errors -eq 0 -and $skipped -eq 0 -and $run -ge $minimumJavaTests)
    if ($ok) { return [pscustomobject]@{ Status = "PASS"; Detail = $detail } }
    return [pscustomobject]@{ Status = "FAIL"; Detail = $detail + " (minimum=$minimumJavaTests); " + (Get-TailText $r.Output) }
}

$pythonBody = @'
$ErrorActionPreference = 'Continue'
& docker run --rm --network none -v "__REPO_ROOT__\mock-processor:/app" -w /app payonce-mock-processor python -m unittest -v test_processor.py
exit $LASTEXITCODE
'@.Replace("__REPO_ROOT__", $repoRoot)

Invoke-CommandCheck -Id "python-tests" -ScriptBody $pythonBody -TimeoutSeconds 240 -Evaluate {
    param($r)
    if ($r.TimedOut) { return [pscustomobject]@{ Status = "FAIL"; Detail = "Timed out after 240s" } }
    $m = [regex]::Match($r.Output, 'Ran\s+(\d+)\s+tests?\s+in')
    $ran = if ($m.Success) { [int]$m.Groups[1].Value } else { 0 }
    $okLine = ($r.Output -match '(?m)^OK(\s|$)') -or ($r.Output -match '(?m)^OK \(')
    $skipped = ($r.Output -match 'skipped=\d+')
    $detail = "exit=$($r.ExitCode); Ran=$ran tests; OK=$okLine; skipped=$skipped"
    $ok = ($r.ExitCode -eq 0 -and $okLine -and -not $skipped -and $ran -ge $minimumPythonTests)
    if ($ok) { return [pscustomobject]@{ Status = "PASS"; Detail = $detail } }
    return [pscustomobject]@{ Status = "FAIL"; Detail = $detail + " (minimum=$minimumPythonTests); " + (Get-TailText $r.Output) }
}

$frontendBuildBody = @'
$ErrorActionPreference = 'Continue'
Set-Location '__REPO_ROOT__\frontend'
& npm.cmd run build
exit $LASTEXITCODE
'@.Replace("__REPO_ROOT__", $repoRoot)

Invoke-CommandCheck -Id "frontend-build" -ScriptBody $frontendBuildBody -TimeoutSeconds 300 -Evaluate {
    param($r)
    if ($r.TimedOut) { return [pscustomobject]@{ Status = "FAIL"; Detail = "Timed out after 300s" } }
    $built = ($r.Output -match 'built in')
    $detail = "exit=$($r.ExitCode); viteBuilt=$built; " + (Get-TailText $r.Output 300)
    if ($r.ExitCode -eq 0 -and $built) { return [pscustomobject]@{ Status = "PASS"; Detail = $detail } }
    return [pscustomobject]@{ Status = "FAIL"; Detail = $detail }
}

$composeBody = @'
$ErrorActionPreference = 'Continue'
Set-Location '__REPO_ROOT__'
& docker compose config -q
exit $LASTEXITCODE
'@.Replace("__REPO_ROOT__", $repoRoot)

Invoke-CommandCheck -Id "compose-config" -ScriptBody $composeBody -TimeoutSeconds 60 -Evaluate {
    param($r)
    if ($r.TimedOut) { return [pscustomobject]@{ Status = "FAIL"; Detail = "Timed out after 60s" } }
    if ($r.ExitCode -eq 0) { return [pscustomobject]@{ Status = "PASS"; Detail = "docker compose config -q exit=0" } }
    return [pscustomobject]@{ Status = "FAIL"; Detail = "exit=$($r.ExitCode); " + (Get-TailText $r.Output) }
}

$promConfigBody = @'
$ErrorActionPreference = 'Continue'
& docker exec payonce-prometheus promtool check config /etc/prometheus/prometheus.yml
exit $LASTEXITCODE
'@

Invoke-CommandCheck -Id "prometheus-config" -ScriptBody $promConfigBody -TimeoutSeconds 60 -Evaluate {
    param($r)
    if ($r.TimedOut) { return [pscustomobject]@{ Status = "FAIL"; Detail = "Timed out after 60s" } }
    $valid = ($r.Output -match 'SUCCESS')
    if ($r.ExitCode -eq 0 -and $valid) { return [pscustomobject]@{ Status = "PASS"; Detail = (Get-TailText $r.Output 300) } }
    return [pscustomobject]@{ Status = "FAIL"; Detail = "exit=$($r.ExitCode); " + (Get-TailText $r.Output) }
}

$promRulesBody = @'
$ErrorActionPreference = 'Continue'
& docker exec payonce-prometheus promtool check rules /etc/prometheus/alerts.yml
exit $LASTEXITCODE
'@

Invoke-CommandCheck -Id "prometheus-rules" -ScriptBody $promRulesBody -TimeoutSeconds 60 -Evaluate {
    param($r)
    if ($r.TimedOut) { return [pscustomobject]@{ Status = "FAIL"; Detail = "Timed out after 60s" } }
    $m = [regex]::Match($r.Output, 'SUCCESS:\s*(\d+)\s+rules found')
    $rules = if ($m.Success) { [int]$m.Groups[1].Value } else { 0 }
    $detail = "exit=$($r.ExitCode); rulesFound=$rules"
    if ($r.ExitCode -eq 0 -and $rules -ge 5) { return [pscustomobject]@{ Status = "PASS"; Detail = $detail } }
    return [pscustomobject]@{ Status = "FAIL"; Detail = $detail + "; " + (Get-TailText $r.Output) }
}

# 2. Service readiness checks (bounded timeouts, verified before live tests)
Invoke-ReadinessCheck -Id "postgres-readiness" -Attempts 5 -DelaySeconds 2 -Check {
    $r = Invoke-BoundedCommand -TimeoutSeconds 60 -ScriptBody @'
$ErrorActionPreference = 'Continue'
& docker exec payonce-postgres pg_isready -U payonce -d payonce
exit $LASTEXITCODE
'@
    if ($r.TimedOut) { return [pscustomobject]@{ Ok = $false; Detail = "pg_isready timed out after 60s" } }
    if ($r.ExitCode -eq 0 -and $r.Output -match 'accepting connections') { return [pscustomobject]@{ Ok = $true; Detail = (Get-TailText $r.Output 200) } }
    return [pscustomobject]@{ Ok = $false; Detail = "exit=$($r.ExitCode); " + (Get-TailText $r.Output 300) }
}

Invoke-ReadinessCheck -Id "redis-readiness" -Attempts 5 -DelaySeconds 2 -Check {
    $r = Invoke-BoundedCommand -TimeoutSeconds 60 -ScriptBody @'
$ErrorActionPreference = 'Continue'
& docker exec payonce-redis redis-cli ping
exit $LASTEXITCODE
'@
    if ($r.TimedOut) { return [pscustomobject]@{ Ok = $false; Detail = "redis-cli timed out after 60s" } }
    if ($r.ExitCode -eq 0 -and $r.Output -match 'PONG') { return [pscustomobject]@{ Ok = $true; Detail = "PONG" } }
    return [pscustomobject]@{ Ok = $false; Detail = "exit=$($r.ExitCode); " + (Get-TailText $r.Output 300) }
}

Invoke-ReadinessCheck -Id "mock-processor-readiness" -Attempts 10 -DelaySeconds 2 -Check {
    $h = Invoke-RestMethod -Uri "http://localhost:8090/health" -TimeoutSec 4
    if ($h.status -eq "UP") { return [pscustomobject]@{ Ok = $true; Detail = "status=UP" } }
    return [pscustomobject]@{ Ok = $false; Detail = "status=$($h.status)" }
}

Invoke-ReadinessCheck -Id "backend-readiness" -Attempts 15 -DelaySeconds 2 -Check {
    $h = Invoke-RestMethod -Uri "http://localhost:8080/v1/health" -TimeoutSec 4
    if ($h.status -eq "UP") { return [pscustomobject]@{ Ok = $true; Detail = "status=UP" } }
    return [pscustomobject]@{ Ok = $false; Detail = "status=$($h.status)" }
}

Invoke-ReadinessCheck -Id "prometheus-readiness" -Attempts 15 -DelaySeconds 2 -Check {
    $healthy = Invoke-RestMethod -Uri "http://localhost:9090/-/healthy" -TimeoutSec 4
    if ([string]$healthy -match 'Healthy') {
        $q = [uri]::EscapeDataString('up{job="payonce-backend"}')
        $resp = Invoke-RestMethod -Uri "http://localhost:9090/api/v1/query?query=$q" -TimeoutSec 5
        $up = $null
        if ($resp.status -eq "success" -and $resp.data.result.Count -gt 0) {
            $up = [string]$resp.data.result[0].value[1]
        }
        if ($up -eq "1") { return [pscustomobject]@{ Ok = $true; Detail = "prometheus healthy; payonce-backend target up=1" } }
        return [pscustomobject]@{ Ok = $false; Detail = "prometheus healthy but payonce-backend target up=$up" }
    }
    return [pscustomobject]@{ Ok = $false; Detail = "unexpected health response: $healthy" }
}

Invoke-ReadinessCheck -Id "tempo-readiness" -Attempts 15 -DelaySeconds 2 -Check {
    $ready = Invoke-RestMethod -Uri "http://localhost:3200/ready" -TimeoutSec 4
    if ([string]$ready -match 'ready') { return [pscustomobject]@{ Ok = $true; Detail = "status=ready" } }
    return [pscustomobject]@{ Ok = $false; Detail = "unexpected response: $ready" }
}

Invoke-ReadinessCheck -Id "grafana-readiness" -Attempts 10 -DelaySeconds 2 -Check {
    $g = Invoke-RestMethod -Uri "http://localhost:3000/api/health" -TimeoutSec 4
    if ($g.database -eq "ok") { return [pscustomobject]@{ Ok = $true; Detail = "database=ok version=$($g.version)" } }
    return [pscustomobject]@{ Ok = $false; Detail = "database=$($g.database)" }
}

Invoke-ReadinessCheck -Id "frontend-readiness" -Attempts 10 -DelaySeconds 2 -Check {
    $resp = Invoke-WebRequest -Uri "http://localhost:5173/" -TimeoutSec 4 -UseBasicParsing
    if ($resp.StatusCode -eq 200 -and $resp.Content -match '<!doctype html') { return [pscustomobject]@{ Ok = $true; Detail = "HTTP 200" } }
    return [pscustomobject]@{ Ok = $false; Detail = "HTTP $($resp.StatusCode)" }
}

# Runtime freshness checks: running services must correspond to current source.
try {
    $jarPath = Join-Path $repoRoot "backend\target\payonce-backend-0.1.0-SNAPSHOT.jar"
    if (-not (Test-Path $jarPath)) {
        Add-GateResult -Id "backend-runtime-freshness" -Kind "READINESS" -Mandatory $true -Status "FAIL" -Detail "Backend JAR missing: $jarPath"
    } else {
        $jar = Get-Item $jarPath
        $newest = Get-ChildItem (Join-Path $repoRoot "backend\src\main") -Recurse -File | Sort-Object LastWriteTime -Descending | Select-Object -First 1
        $javaProcs = @(Get-CimInstance Win32_Process -Filter "Name='java.exe'" -ErrorAction SilentlyContinue | Where-Object { $_.CommandLine -match 'payonce-backend-0\.1\.0-SNAPSHOT\.jar' })
        $jarFresh = ($jar.LastWriteTime -ge $newest.LastWriteTime)
        $running = ($javaProcs.Count -eq 1)
        $detail = "jarTime=$($jar.LastWriteTime.ToString('s')) newestSource=$($newest.LastWriteTime.ToString('s')) fresh=$jarFresh backendJavaProcesses=$($javaProcs.Count)"
        if ($jarFresh -and $running) {
            Add-GateResult -Id "backend-runtime-freshness" -Kind "READINESS" -Mandatory $true -Status "PASS" -Detail $detail
        } else {
            Add-GateResult -Id "backend-runtime-freshness" -Kind "READINESS" -Mandatory $true -Status "FAIL" -Detail $detail
        }
    }
} catch {
    Add-GateResult -Id "backend-runtime-freshness" -Kind "READINESS" -Mandatory $true -Status "FAIL" -Detail ("gate error: " + $_.Exception.Message)
}

try {
    $md5 = Invoke-BoundedCommand -TimeoutSeconds 60 -ScriptBody @'
$ErrorActionPreference = 'Continue'
& docker exec payonce-mock-processor md5sum /app/app.py /app/telemetry.py
exit $LASTEXITCODE
'@
    if ($md5.TimedOut -or $md5.ExitCode -ne 0) {
        Add-GateResult -Id "mock-processor-runtime-freshness" -Kind "READINESS" -Mandatory $true -Status "FAIL" -Detail ("md5 command failed exit=$($md5.ExitCode) timedOut=$($md5.TimedOut)")
    } else {
        $pairs = [regex]::Matches($md5.Output, '(?m)^([0-9a-f]{32})\s+/app/(app\.py|telemetry\.py)')
        $containerHashes = @{}
        foreach ($p in $pairs) { $containerHashes[$p.Groups[2].Value] = $p.Groups[1].Value.ToLower() }
        $hostApp = (Get-FileHash (Join-Path $repoRoot "mock-processor\app.py") -Algorithm MD5).Hash.ToLower()
        $hostTelemetry = (Get-FileHash (Join-Path $repoRoot "mock-processor\telemetry.py") -Algorithm MD5).Hash.ToLower()
        $appMatch = ($containerHashes.ContainsKey("app.py") -and $containerHashes["app.py"] -eq $hostApp)
        $telMatch = ($containerHashes.ContainsKey("telemetry.py") -and $containerHashes["telemetry.py"] -eq $hostTelemetry)
        $detail = "appMatch=$appMatch telemetryMatch=$telMatch containerTelemetry=$($containerHashes['telemetry.py']) hostTelemetry=$hostTelemetry"
        if ($appMatch -and $telMatch) {
            Add-GateResult -Id "mock-processor-runtime-freshness" -Kind "READINESS" -Mandatory $true -Status "PASS" -Detail $detail
        } else {
            Add-GateResult -Id "mock-processor-runtime-freshness" -Kind "READINESS" -Mandatory $true -Status "FAIL" -Detail $detail
        }
    }
} catch {
    Add-GateResult -Id "mock-processor-runtime-freshness" -Kind "READINESS" -Mandatory $true -Status "FAIL" -Detail ("gate error: " + $_.Exception.Message)
}

# 3. Live tests only after service readiness is verified.
$readinessFailures = @($script:gateResults | Where-Object { $_.kind -eq "READINESS" -and $_.status -ne "PASS" })
if ($readinessFailures.Count -gt 0) {
    $failedIds = ($readinessFailures | ForEach-Object { $_.id }) -join ", "
    Add-GateResult -Id "playwright-e2e" -Kind "LIVE_TEST" -Mandatory $true -Status "NOT TESTED" -Detail "Skipped because service readiness failed: $failedIds"
    Add-GateResult -Id "phase8-live-experiments" -Kind "LIVE_TEST" -Mandatory $true -Status "NOT TESTED" -Detail "Skipped because service readiness failed: $failedIds"
} else {
    $playwrightBody = @'
$ErrorActionPreference = 'Continue'
Set-Location '__REPO_ROOT__\frontend'
& npx.cmd playwright test --reporter=list
exit $LASTEXITCODE
'@.Replace("__REPO_ROOT__", $repoRoot)

    Invoke-CommandCheck -Id "playwright-e2e" -ScriptBody $playwrightBody -TimeoutSeconds 420 -Evaluate {
        param($r)
        if ($r.TimedOut) { return [pscustomobject]@{ Status = "FAIL"; Detail = "Timed out after 420s" } }
        $passedMatch = [regex]::Match($r.Output, '(\d+)\s+passed')
        $failedMatch = [regex]::Match($r.Output, '(\d+)\s+failed')
        $skippedMatch = [regex]::Match($r.Output, '(\d+)\s+skipped')
        $passed = if ($passedMatch.Success) { [int]$passedMatch.Groups[1].Value } else { 0 }
        $failed = if ($failedMatch.Success) { [int]$failedMatch.Groups[1].Value } else { 0 }
        $skipped = if ($skippedMatch.Success) { [int]$skippedMatch.Groups[1].Value } else { 0 }
        $detail = "exit=$($r.ExitCode); passed=$passed failed=$failed skipped=$skipped (minimum=$minimumPlaywrightTests)"
        if ($r.ExitCode -eq 0 -and $failed -eq 0 -and $skipped -eq 0 -and $passed -ge $minimumPlaywrightTests) {
            return [pscustomobject]@{ Status = "PASS"; Detail = $detail }
        }
        return [pscustomobject]@{ Status = "FAIL"; Detail = $detail + "; " + (Get-TailText $r.Output) }
    }

    $experimentsBody = @'
$ErrorActionPreference = 'Continue'
& powershell.exe -NoProfile -ExecutionPolicy Bypass -File '__REPO_ROOT__\scripts\run-phase8-experiments.ps1'
exit $LASTEXITCODE
'@.Replace("__REPO_ROOT__", $repoRoot)

    Invoke-CommandCheck -Id "phase8-live-experiments" -ScriptBody $experimentsBody -TimeoutSeconds 420 -Evaluate {
        param($r)
        if ($r.TimedOut) { return [pscustomobject]@{ Status = "FAIL"; Detail = "Timed out after 420s" } }
        $m = [regex]::Match($r.Output, 'LIVE_EXPERIMENTS_SUMMARY total=(\d+) pass=(\d+) fail=(\d+)')
        $total = if ($m.Success) { [int]$m.Groups[1].Value } else { 0 }
        $pass = if ($m.Success) { [int]$m.Groups[2].Value } else { 0 }
        $fail = if ($m.Success) { [int]$m.Groups[3].Value } else { 0 }
        $detail = "exit=$($r.ExitCode); total=$total pass=$pass fail=$fail (minimum=$minimumLiveExperiments)"
        if ($r.ExitCode -eq 0 -and $m.Success -and $total -ge $minimumLiveExperiments -and $fail -eq 0 -and $pass -eq $total) {
            return [pscustomobject]@{ Status = "PASS"; Detail = $detail }
        }
        return [pscustomobject]@{ Status = "FAIL"; Detail = $detail + "; " + (Get-TailText $r.Output) }
    }
}

$historicalEvidence = @(
    [pscustomobject]@{ id = "EXP-05"; source = "HISTORICAL"; status = "NOT TESTED"; detail = "Recorded in docs/phase8-completion-checklist.md; simulation benchmark was not re-executed by this gate." },
    [pscustomobject]@{ id = "EXP-06"; source = "HISTORICAL"; status = "NOT TESTED"; detail = "Recorded in docs/phase8-completion-checklist.md; refund response-loss benchmark was not re-executed by this gate." },
    [pscustomobject]@{ id = "EXP-08"; source = "HISTORICAL"; status = "NOT TESTED"; detail = "Recorded in docs/phase8-completion-checklist.md; telemetry outage experiment was not re-executed by this gate (requires stopping Tempo)." },
    [pscustomobject]@{ id = "EXP-09-alert-lifecycle"; source = "HISTORICAL"; status = "NOT TESTED"; detail = "Raw evidence file docs/evidence/phase8/exp09-recovered.json is absent from the working tree (preserved in git stash). Live rule count is re-checked by phase8-live-experiments." },
    [pscustomobject]@{ id = "GRAFANA-DASHBOARDS"; source = "HISTORICAL"; status = "NOT TESTED"; detail = "Four dashboard screenshots were historically verified; screenshots were not re-verified by this gate." }
)

$evaluation = Get-GateEvaluation -Results $script:gateResults -MandatoryIds $mandatoryCheckIds
Write-Host ""
Write-Host "=== Historical evidence (NOT current executions; does not count toward PASS) ==="
$historicalEvidence | Select-Object id, source, status, detail | Format-Table -AutoSize -Wrap
Write-Host ""
Write-GateEvaluationOutput -Evaluation $evaluation

$branch = ""
$commit = ""
try { $branch = (& git -C $repoRoot rev-parse --abbrev-ref HEAD).Trim() } catch {}
try { $commit = (& git -C $repoRoot rev-parse --short HEAD).Trim() } catch {}

$outputObject = [pscustomobject]@{
    generatedAt = (Get-Date).ToString("o")
    branch = $branch
    commit = $commit
    overallStatus = $evaluation.OverallStatus
    mandatoryChecks = $mandatoryCheckIds
    missingMandatory = $evaluation.MissingMandatory
    failedMandatory = $evaluation.FailedMandatory
    notTestedMandatory = $evaluation.NotTestedMandatory
    results = $evaluation.Results
    historicalEvidence = $historicalEvidence
}
$outDir = Split-Path -Parent $OutputFile
if ($outDir -and -not (Test-Path $outDir)) { New-Item -ItemType Directory -Path $outDir -Force | Out-Null }
$json = $outputObject | ConvertTo-Json -Depth 8
$utf8NoBom = New-Object System.Text.UTF8Encoding($false)
[System.IO.File]::WriteAllText($OutputFile, $json, $utf8NoBom)
Write-Host "Gate results written to: $OutputFile"

if ($evaluation.OverallStatus -eq "PASS") { exit 0 }
exit 1
