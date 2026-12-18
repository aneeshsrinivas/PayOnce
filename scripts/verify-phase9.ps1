param(
    [switch]$SelfTest,
    [string]$EvaluateResultsFile = "",
    [string]$OutputFile = ""
)

$ErrorActionPreference = "Stop"
$repoRoot = Split-Path -Parent $PSScriptRoot
if (-not $OutputFile) { $OutputFile = Join-Path $repoRoot "results\phase9-acceptance-gate.json" }

$mandatoryCheckIds = @(
    "branch-correct",
    "container-source-files",
    "nginx-config-validation",
    "compose-config",
    "compose-loopback-bindings",
    "compose-volume-network",
    "ci-workflow-present",
    "env-example-documented",
    "docs-present",
    "backend-image-fresh",
    "frontend-image-fresh",
    "mock-processor-image-fresh",
    "backend-image-nonroot",
    "compose-build",
    "java-tests",
    "python-tests",
    "frontend-build",
    "playwright-e2e",
    "phase8-live-experiments",
    "prometheus-config",
    "prometheus-rules",
    "git-diff-check",
    "git-env-hygiene",
    "graceful-shutdown-config",
    "postgres-readiness",
    "redis-readiness",
    "mock-processor-readiness",
    "backend-readiness",
    "frontend-readiness",
    "frontend-proxy-health",
    "frontend-spa-fallback",
    "frontend-actuator-isolation",
    "frontend-security-headers",
    "prometheus-readiness",
    "prometheus-auth",
    "tempo-readiness",
    "tempo-traces",
    "grafana-readiness",
    "runtime-normal-payment",
    "runtime-drop-recovery",
    "runtime-settle-success",
    "runtime-settle-failure",
    "runtime-idempotency",
    "runtime-duplicate-refund",
    "runtime-reconciliation",
    "runtime-restart-persistence",
    "performance-verification",
    "container-data-preserved",
    "reconciliation-findings-preserved",
    "flyway-schema-version"
)
$runtimeScenarioIds = @(
    "normal-payment",
    "drop-recovery",
    "settle-success",
    "settle-failure",
    "idempotency",
    "duplicate-refund",
    "reconciliation",
    "restart-persistence"
)
# Minimum test counts guard against silent test-discovery regressions.
$minimumJavaTests = 70
$minimumPythonTests = 13
$minimumPlaywrightTests = 9
$minimumLiveExperiments = 7
$expectedBranch = "feature/phase9-deployment-readiness"

$script:gateResults = @()

function Add-GateResult {
    param(
        [string]$Id,
        [string]$Kind,
        [bool]$Mandatory,
        [string]$Status,
        [string]$Detail
    )
    $script:gateResults = @($script:gateResults | Where-Object { $_.id -ne $Id })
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
    $tmp = Join-Path ([System.IO.Path]::GetTempPath()) ("payonce-p9gate-" + [guid]::NewGuid().ToString("N"))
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
    Write-Host ("SELF_TEST mandatoryChecks=" + $mandatoryCheckIds.Count)
    foreach ($case in $cases) {
        $eval = Get-GateEvaluation -Results $case.Results -MandatoryIds $mandatoryCheckIds
        $ok = ($eval.OverallStatus -eq $case.Expected)
        Write-Host ("SELF_TEST case={0} expected={1} actual={2} missing=[{3}] failed=[{4}] notTested=[{5}] -> {6}" -f `
            $case.Name, $case.Expected, $eval.OverallStatus, ($eval.MissingMandatory -join ","), `
            ($eval.FailedMandatory -join ","), ($eval.NotTestedMandatory -join ","), $(if ($ok) { "OK" } else { "WRONG" }))
        if (-not $ok) { $failures++ }
    }
    if ($mandatoryCheckIds.Count -lt 35) {
        Write-Host "SELF_TEST gate has fewer than 35 mandatory checks"
        $failures++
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

$branch = ""
$commit = ""
try { $branch = (& git -C $repoRoot rev-parse --abbrev-ref HEAD).Trim() } catch {}
try { $commit = (& git -C $repoRoot rev-parse --short HEAD).Trim() } catch {}
Write-Host "=== Phase 9 Deployment Readiness Acceptance Gate (branch: $branch, commit: $commit) ==="
Write-Host "Mandatory checks: $($mandatoryCheckIds.Count)"

function Add-DirectResult {
    param([string]$Id, [string]$Kind, [string]$Status, [string]$Detail)
    Add-GateResult -Id $Id -Kind $Kind -Mandatory $true -Status $Status -Detail $Detail
}

function Get-HttpResponse {
    param([string]$Url, [hashtable]$Headers = @{}, [int]$TimeoutSec = 10)
    try {
        $r = Invoke-WebRequest -Uri $Url -Headers $Headers -UseBasicParsing -TimeoutSec $TimeoutSec
        return [pscustomobject]@{ Status = [int]$r.StatusCode; Content = [string]$r.Content; Headers = $r.Headers; Error = "" }
    } catch {
        $status = -1
        try {
            if ($_.Exception.Response -and $_.Exception.Response.StatusCode) {
                $status = [int]$_.Exception.Response.StatusCode.value__
            }
        } catch {}
        return [pscustomobject]@{ Status = $status; Content = ""; Headers = $null; Error = $_.Exception.Message }
    }
}

# ---------------------------------------------------------------------------
# 1. Branch, repository hygiene and static configuration checks
# ---------------------------------------------------------------------------
try {
    if ($branch -eq $expectedBranch) {
        Add-DirectResult -Id "branch-correct" -Kind "STATIC" -Status "PASS" -Detail "branch=$branch"
    } else {
        Add-DirectResult -Id "branch-correct" -Kind "STATIC" -Status "FAIL" -Detail "branch=$branch expected=$expectedBranch"
    }
} catch {
    Add-DirectResult -Id "branch-correct" -Kind "STATIC" -Status "FAIL" -Detail $_.Exception.Message
}

try {
    $required = @(
        "Dockerfile",
        ".dockerignore"
    )
    $sourceFiles = @(
        "backend\Dockerfile",
        "backend\.dockerignore",
        "frontend\Dockerfile",
        "frontend\.dockerignore",
        "frontend\nginx.conf",
        "mock-processor\.dockerignore",
        "observability\prometheus\prometheus.yml"
    )
    $missingFiles = @()
    foreach ($f in $sourceFiles) {
        if (-not (Test-Path (Join-Path $repoRoot $f))) { $missingFiles += $f }
    }
    $composeText = Get-Content (Join-Path $repoRoot "docker-compose.yml") -Raw
    $hasDockerfileRefs = ($composeText -match 'backend:\s*\r?\n\s*build:') -and ($composeText -match 'frontend:\s*\r?\n\s*build:')
    if ($missingFiles.Count -eq 0 -and $hasDockerfileRefs) {
        Add-DirectResult -Id "container-source-files" -Kind "STATIC" -Status "PASS" -Detail "all container build/proxy files present and referenced by Compose"
    } else {
        Add-DirectResult -Id "container-source-files" -Kind "STATIC" -Status "FAIL" -Detail ("missing=[" + ($missingFiles -join ",") + "] composeReferences=$hasDockerfileRefs")
    }
} catch {
    Add-DirectResult -Id "container-source-files" -Kind "STATIC" -Status "FAIL" -Detail $_.Exception.Message
}

$nginxBody = @'
$ErrorActionPreference = 'Continue'
& docker run --rm --entrypoint nginx payonce-frontend:latest -t
exit $LASTEXITCODE
'@
Invoke-CommandCheck -Id "nginx-config-validation" -ScriptBody $nginxBody -TimeoutSeconds 90 -Evaluate {
    param($r)
    if ($r.TimedOut) { return [pscustomobject]@{ Status = "FAIL"; Detail = "Timed out after 90s" } }
    $ok = ($r.ExitCode -eq 0 -and $r.Output -match 'syntax is ok' -and $r.Output -match 'test is successful')
    if ($ok) { return [pscustomobject]@{ Status = "PASS"; Detail = "nginx -t syntax ok, test successful (standalone image with Docker DNS resolver)" } }
    return [pscustomobject]@{ Status = "FAIL"; Detail = "exit=$($r.ExitCode); " + (Get-TailText $r.Output) }
}

$composeBody = @'
$ErrorActionPreference = 'Continue'
Set-Location '__REPO_ROOT__'
& docker compose --profile observability config -q
exit $LASTEXITCODE
'@.Replace("__REPO_ROOT__", $repoRoot)
Invoke-CommandCheck -Id "compose-config" -ScriptBody $composeBody -TimeoutSeconds 60 -Evaluate {
    param($r)
    if ($r.TimedOut) { return [pscustomobject]@{ Status = "FAIL"; Detail = "Timed out after 60s" } }
    if ($r.ExitCode -eq 0) { return [pscustomobject]@{ Status = "PASS"; Detail = "docker compose --profile observability config -q exit=0" } }
    return [pscustomobject]@{ Status = "FAIL"; Detail = "exit=$($r.ExitCode); " + (Get-TailText $r.Output) }
}

try {
    $cfgRaw = (& docker compose --profile observability config --format json 2>$null | Out-String)
    $cfg = $cfgRaw | ConvertFrom-Json
    $published = @()
    $badHosts = @()
    foreach ($svcProp in $cfg.services.PSObject.Properties) {
        $svcName = $svcProp.Name
        $svc = $svcProp.Value
        if ($svc.ports) {
            foreach ($p in @($svc.ports)) {
                $published += "$svcName`:$($p.published)->$($p.target)"
                if ([string]$p.host_ip -ne "127.0.0.1") { $badHosts += "$svcName host_ip=$($p.host_ip)" }
            }
        }
    }
    if ($published.Count -gt 0 -and $badHosts.Count -eq 0) {
        Add-DirectResult -Id "compose-loopback-bindings" -Kind "STATIC" -Status "PASS" -Detail ("all $($published.Count) published ports bound to 127.0.0.1: " + ($published -join ", "))
    } else {
        Add-DirectResult -Id "compose-loopback-bindings" -Kind "STATIC" -Status "FAIL" -Detail ("published=$($published.Count) nonLoopback=[" + ($badHosts -join "; ") + "]")
    }

    $volumeNames = @($cfg.volumes.PSObject.Properties.Name)
    $neededVolumes = @("pgdata", "mockdata", "promdata", "grafanadata")
    $missingVolumes = @($neededVolumes | Where-Object { $volumeNames -notcontains $_ })
    $subnet = [string]$cfg.networks.payonce.ipam.config[0].subnet
    $frontendIp = [string]$cfg.services.frontend.networks.payonce.ipv4_address
    $promProfile = @($cfg.services.prometheus.profiles) -contains "observability"
    $grafProfile = @($cfg.services.grafana.profiles) -contains "observability"
    $tempoProfile = @($cfg.services.tempo.profiles) -contains "observability"
    $ok = ($missingVolumes.Count -eq 0 -and $subnet -eq "172.28.0.0/24" -and $frontendIp -eq "172.28.0.10" -and $promProfile -and $grafProfile -and $tempoProfile)
    $detail = "volumes=[$($volumeNames -join ',')] missing=[$($missingVolumes -join ',')] subnet=$subnet frontendIp=$frontendIp observabilityProfile=$($promProfile -and $grafProfile -and $tempoProfile)"
    if ($ok) { Add-DirectResult -Id "compose-volume-network" -Kind "STATIC" -Status "PASS" -Detail $detail }
    else { Add-DirectResult -Id "compose-volume-network" -Kind "STATIC" -Status "FAIL" -Detail $detail }
} catch {
    Add-DirectResult -Id "compose-loopback-bindings" -Kind "STATIC" -Status "FAIL" -Detail ("compose config parse failed: " + $_.Exception.Message)
    Add-DirectResult -Id "compose-volume-network" -Kind "STATIC" -Status "FAIL" -Detail ("compose config parse failed: " + $_.Exception.Message)
}

try {
    $ciPath = Join-Path $repoRoot ".github\workflows\ci.yml"
    if (Test-Path $ciPath) {
        $ciText = Get-Content $ciPath -Raw
        $needed = @("backend-tests", "python-tests", "frontend-build", "container-e2e", "docker compose", "playwright test", "unittest", "mvnw", "npm ci")
        $missingTokens = @($needed | Where-Object { $ciText -notmatch [regex]::Escape($_) })
        if ($missingTokens.Count -eq 0) {
            Add-DirectResult -Id "ci-workflow-present" -Kind "STATIC" -Status "PASS" -Detail "ci.yml defines backend, python, frontend and container E2E jobs (not executed on GitHub from this environment)"
        } else {
            Add-DirectResult -Id "ci-workflow-present" -Kind "STATIC" -Status "FAIL" -Detail ("missing tokens: " + ($missingTokens -join ", "))
        }
    } else {
        Add-DirectResult -Id "ci-workflow-present" -Kind "STATIC" -Status "FAIL" -Detail ".github/workflows/ci.yml missing"
    }
} catch {
    Add-DirectResult -Id "ci-workflow-present" -Kind "STATIC" -Status "FAIL" -Detail $_.Exception.Message
}

try {
    $envPath = Join-Path $repoRoot ".env.example"
    $envText = if (Test-Path $envPath) { Get-Content $envPath -Raw } else { "" }
    $neededVars = @("POSTGRES_PASSWORD", "WEBHOOK_SECRET", "INTERNAL_LEDGER_TOKEN", "PAYONCE_JWT_SECRET", "PAYONCE_PROMETHEUS_TOKEN", "CORS_ALLOWED_ORIGINS", "GRAFANA_ADMIN_PASSWORD", "VITE_API_BASE_URL", "PAYONCE_TRUSTED_PROXIES")
    $missingVars = @($neededVars | Where-Object { $envText -notmatch ("(?m)^" + [regex]::Escape($_) + "=") })
    if ($missingVars.Count -eq 0 -and $envText -match 'DEVELOPMENT-ONLY') {
        Add-DirectResult -Id "env-example-documented" -Kind "STATIC" -Status "PASS" -Detail "$($neededVars.Count) required variables documented with development-only warning"
    } else {
        Add-DirectResult -Id "env-example-documented" -Kind "STATIC" -Status "FAIL" -Detail ("missing=[" + ($missingVars -join ",") + "] warning=$($envText -match 'DEVELOPMENT-ONLY')")
    }
} catch {
    Add-DirectResult -Id "env-example-documented" -Kind "STATIC" -Status "FAIL" -Detail $_.Exception.Message
}

try {
    $docsNeeded = @(
        "README.md",
        "docs\deployment-guide.md",
        "docs\operational-runbook.md",
        "docs\phase9-acceptance-report.md",
        "docs\phase9-implementation-checklist.md"
    )
    $missingDocs = @($docsNeeded | Where-Object { -not (Test-Path (Join-Path $repoRoot $_)) })
    $readmeText = if (Test-Path (Join-Path $repoRoot "README.md")) { Get-Content (Join-Path $repoRoot "README.md") -Raw } else { "" }
    $hasDiagrams = ($readmeText -match '```mermaid\s*\r?\n\s*flowchart') -and ($readmeText -match '```mermaid\s*\r?\n\s*sequenceDiagram')
    if ($missingDocs.Count -eq 0 -and $hasDiagrams) {
        Add-DirectResult -Id "docs-present" -Kind "STATIC" -Status "PASS" -Detail "README (with Mermaid architecture + sequence diagrams), deployment guide, runbook, Phase 9 report and checklist present"
    } else {
        Add-DirectResult -Id "docs-present" -Kind "STATIC" -Status "FAIL" -Detail ("missingDocs=[" + ($missingDocs -join ",") + "] mermaidDiagrams=$hasDiagrams")
    }
} catch {
    Add-DirectResult -Id "docs-present" -Kind "STATIC" -Status "FAIL" -Detail $_.Exception.Message
}

try {
    $previousErrorAction = $ErrorActionPreference
    $ErrorActionPreference = "Continue"
    try {
        $diffLines = @(& git -C $repoRoot diff --check 2>&1 | ForEach-Object { "$_" })
        $diffExit = $LASTEXITCODE
    } finally {
        $ErrorActionPreference = $previousErrorAction
    }
    # With core.autocrlf=true Git prints advisory LF/CRLF notices to stderr even
    # when the diff has no whitespace errors. Ignore only those advisory lines;
    # any real diff --check finding or non-zero exit still fails this check.
    $diffProblems = @($diffLines | Where-Object { $_ -notmatch '^warning: in the working copy of ' })
    if ($diffExit -eq 0 -and $diffProblems.Count -eq 0) {
        Add-DirectResult -Id "git-diff-check" -Kind "STATIC" -Status "PASS" -Detail "git diff --check exit=0 (no whitespace/conflict marker errors; advisory CRLF notices ignored)"
    } else {
        Add-DirectResult -Id "git-diff-check" -Kind "STATIC" -Status "FAIL" -Detail ("exit=$diffExit; " + (Get-TailText ($diffProblems -join "`n") 600))
    }
} catch {
    Add-DirectResult -Id "git-diff-check" -Kind "STATIC" -Status "FAIL" -Detail $_.Exception.Message
}

try {
    $trackedEnv = (& git -C $repoRoot ls-files .env 2>$null | Out-String).Trim()
    & git -C $repoRoot check-ignore .env *> $null
    $ignoredExit = $LASTEXITCODE
    if (-not $trackedEnv -and $ignoredExit -eq 0) {
        Add-DirectResult -Id "git-env-hygiene" -Kind "STATIC" -Status "PASS" -Detail ".env is ignored and not tracked by Git"
    } else {
        Add-DirectResult -Id "git-env-hygiene" -Kind "STATIC" -Status "FAIL" -Detail "trackedEnv=[$trackedEnv] check-ignore-exit=$ignoredExit"
    }
} catch {
    Add-DirectResult -Id "git-env-hygiene" -Kind "STATIC" -Status "FAIL" -Detail $_.Exception.Message
}

try {
    $appYml = Get-Content (Join-Path $repoRoot "backend\src\main\resources\application.yml") -Raw
    $backendDocker = Get-Content (Join-Path $repoRoot "backend\Dockerfile") -Raw
    $composeRaw = Get-Content (Join-Path $repoRoot "docker-compose.yml") -Raw
    $ok = ($appYml -match '(?m)^\s*shutdown:\s*graceful\s*$') -and ($appYml -match '(?m)^\s*timeout-per-shutdown-phase:\s*20s\s*$') -and ($backendDocker -match '(?m)^STOPSIGNAL\s+SIGTERM\s*$') -and ($composeRaw -match '(?m)^\s*stop_grace_period:\s*30s\s*$')
    if ($ok) {
        Add-DirectResult -Id "graceful-shutdown-config" -Kind "STATIC" -Status "PASS" -Detail "server.shutdown=graceful, timeout-per-shutdown-phase=20s, Dockerfile STOPSIGNAL SIGTERM, compose stop_grace_period=30s"
    } else {
        Add-DirectResult -Id "graceful-shutdown-config" -Kind "STATIC" -Status "FAIL" -Detail "one or more graceful shutdown settings missing"
    }
} catch {
    Add-DirectResult -Id "graceful-shutdown-config" -Kind "STATIC" -Status "FAIL" -Detail $_.Exception.Message
}

try {
    $backendDockerText = Get-Content (Join-Path $repoRoot "backend\Dockerfile") -Raw
    $frontendDockerText = Get-Content (Join-Path $repoRoot "frontend\Dockerfile") -Raw
    $nginxText = Get-Content (Join-Path $repoRoot "frontend\nginx.conf") -Raw
    $ok = ($backendDockerText -match 'eclipse-temurin:21-jre-alpine') -and ($backendDockerText -match '(?m)^USER\s+payonce\s*$') -and ($backendDockerText -match 'org\.opencontainers\.image\.title') -and ($frontendDockerText -match 'nginx:1\.27-alpine') -and ($frontendDockerText -match 'org\.opencontainers\.image\.title') -and ($nginxText -match 'proxy_pass\s+\$payonce_backend') -and ($nginxText -match 'proxy_set_header X-Forwarded-For \$remote_addr')
    if ($ok) {
        Add-DirectResult -Id "compose-network-trust-config" -Kind "STATIC" -Status "PASS" -Detail "multi-stage images, labels, nginx dynamic proxy with XFF overwrite"
    } else {
        Add-DirectResult -Id "compose-network-trust-config" -Kind "STATIC" -Status "FAIL" -Detail "container/nginx trust configuration token missing"
    }
} catch {
    Add-DirectResult -Id "compose-network-trust-config" -Kind "STATIC" -Status "FAIL" -Detail $_.Exception.Message
}

# ---------------------------------------------------------------------------
# 2. Image build and freshness checks
# ---------------------------------------------------------------------------
$buildBody = @'
$ErrorActionPreference = 'Continue'
Set-Location '__REPO_ROOT__'
& docker compose build backend frontend mock-processor
if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }
# Force-recreate the core application containers so verification runs the exact
# image tags just built. BuildKit may produce a new image ID with a preserved
# layer creation timestamp even when source content is unchanged; without
# --force-recreate Compose can leave older container instances on old image IDs.
& docker compose up -d --no-deps --force-recreate backend frontend mock-processor
if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }
$deadline = (Get-Date).AddMinutes(15)
while ((Get-Date) -lt $deadline) {
    try {
        $b = Invoke-RestMethod -Uri 'http://localhost:8080/v1/health' -TimeoutSec 4
        $f = Invoke-RestMethod -Uri 'http://localhost:5173/v1/health' -TimeoutSec 4
        $m = Invoke-RestMethod -Uri 'http://localhost:8090/health' -TimeoutSec 4
        if ($b.status -eq 'UP' -and $f.status -eq 'UP' -and $m.status -eq 'UP') {
            Write-Output 'COMPOSE_UP_READY=True'
            exit 0
        }
    } catch {}
    Start-Sleep -Seconds 5
}
Write-Output 'COMPOSE_UP_READY=False'
exit 1
'@.Replace("__REPO_ROOT__", $repoRoot)
Invoke-CommandCheck -Id "compose-build" -ScriptBody $buildBody -TimeoutSeconds 3600 -Evaluate {
    param($r)
    if ($r.TimedOut) { return [pscustomobject]@{ Status = "FAIL"; Detail = "Timed out after 3600s" } }
    if ($r.ExitCode -eq 0) { return [pscustomobject]@{ Status = "PASS"; Detail = "docker compose build + up -d --no-deps backend/frontend/mock-processor exit=0; endpoints UP; " + (Get-TailText $r.Output 400) } }
    return [pscustomobject]@{ Status = "FAIL"; Detail = "exit=$($r.ExitCode); " + (Get-TailText $r.Output) }
}

function Test-ImageFreshness {
    param(
        [string]$Id,
        [string]$ImageTag,
        [string]$ContainerName
    )
    try {
        $imgId = (& docker image inspect $ImageTag --format '{{.Id}}' 2>&1 | Out-String).Trim()
        if ($LASTEXITCODE -ne 0 -or -not $imgId) {
            Add-DirectResult -Id $Id -Kind "BUILD" -Status "FAIL" -Detail "image $ImageTag not found"
            return
        }
        $createdRaw = (& docker image inspect $ImageTag --format '{{.Created}}' 2>&1 | Out-String).Trim()
        $created = [datetimeoffset]::Parse($createdRaw).UtcDateTime
        $containerImg = (& docker inspect $ContainerName --format '{{.Image}}' 2>&1 | Out-String).Trim()
        $containerMatch = ($containerImg -eq $imgId)
        $buildResult = $script:gateResults | Where-Object { $_.id -eq "compose-build" } | Select-Object -First 1
        $builtThisGate = ($buildResult -and $buildResult.status -eq "PASS")
        # BuildKit caches layers by content hash, so an unchanged source can keep an
        # older image Created timestamp even after a successful rebuild. Freshness is
        # enforced by the content-addressed compose build and container recreation.
        $detail = "image=$ImageTag id=$($imgId.Substring(0,[Math]::Min(19,$imgId.Length))) created=$($created.ToString('s')) composeBuildPassed=$builtThisGate runningContainerMatchesImage=$containerMatch"
        if ($builtThisGate -and $containerMatch) {
            Add-DirectResult -Id $Id -Kind "BUILD" -Status "PASS" -Detail $detail
        } else {
            Add-DirectResult -Id $Id -Kind "BUILD" -Status "FAIL" -Detail $detail
        }
    } catch {
        Add-DirectResult -Id $Id -Kind "BUILD" -Status "FAIL" -Detail ("freshness check error: " + $_.Exception.Message)
    }
}

Test-ImageFreshness -Id "backend-image-fresh" -ImageTag "payonce-backend:latest" -ContainerName "payonce-backend"
Test-ImageFreshness -Id "frontend-image-fresh" -ImageTag "payonce-frontend:latest" -ContainerName "payonce-frontend"
Test-ImageFreshness -Id "mock-processor-image-fresh" -ImageTag "payonce-mock-processor:latest" -ContainerName "payonce-mock-processor"

try {
    $user = (& docker image inspect payonce-backend:latest --format '{{.Config.User}}' 2>&1 | Out-String).Trim()
    if ($user -eq "payonce") {
        Add-DirectResult -Id "backend-image-nonroot" -Kind "SECURITY" -Status "PASS" -Detail "backend runtime image USER=payonce (non-root)"
    } else {
        Add-DirectResult -Id "backend-image-nonroot" -Kind "SECURITY" -Status "FAIL" -Detail "backend runtime image USER='$user' expected 'payonce'"
    }
} catch {
    Add-DirectResult -Id "backend-image-nonroot" -Kind "SECURITY" -Status "FAIL" -Detail $_.Exception.Message
}

# ---------------------------------------------------------------------------
# 3. Unit, build and static validation suites
# ---------------------------------------------------------------------------
$javaBody = @'
$ErrorActionPreference = 'Continue'
Set-Location '__REPO_ROOT__\backend'
& .\mvnw.cmd test
exit $LASTEXITCODE
'@.Replace("__REPO_ROOT__", $repoRoot)
Invoke-CommandCheck -Id "java-tests" -ScriptBody $javaBody -TimeoutSeconds 2400 -Evaluate {
    param($r)
    if ($r.TimedOut) { return [pscustomobject]@{ Status = "FAIL"; Detail = "Timed out after 2400s" } }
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
Invoke-CommandCheck -Id "frontend-build" -ScriptBody $frontendBuildBody -TimeoutSeconds 420 -Evaluate {
    param($r)
    if ($r.TimedOut) { return [pscustomobject]@{ Status = "FAIL"; Detail = "Timed out after 420s" } }
    $built = ($r.Output -match 'built in')
    $detail = "exit=$($r.ExitCode); viteBuilt=$built; " + (Get-TailText $r.Output 300)
    if ($r.ExitCode -eq 0 -and $built) { return [pscustomobject]@{ Status = "PASS"; Detail = $detail } }
    return [pscustomobject]@{ Status = "FAIL"; Detail = $detail }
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

# ---------------------------------------------------------------------------
# 4. Container readiness and security/observability runtime checks
# ---------------------------------------------------------------------------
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
    if ($h.status -eq "UP") { return [pscustomobject]@{ Ok = $true; Detail = "status=UP service=$($h.service)" } }
    return [pscustomobject]@{ Ok = $false; Detail = "status=$($h.status)" }
}

Invoke-ReadinessCheck -Id "backend-readiness" -Attempts 45 -DelaySeconds 2 -Check {
    $h = Invoke-RestMethod -Uri "http://localhost:8080/v1/health" -TimeoutSec 4
    if ($h.status -eq "UP") { return [pscustomobject]@{ Ok = $true; Detail = "status=UP" } }
    return [pscustomobject]@{ Ok = $false; Detail = "status=$($h.status)" }
}

Invoke-ReadinessCheck -Id "frontend-readiness" -Attempts 10 -DelaySeconds 2 -Check {
    $resp = Invoke-WebRequest -Uri "http://localhost:5173/" -TimeoutSec 4 -UseBasicParsing
    if ($resp.StatusCode -eq 200 -and $resp.Content -match '<!doctype html') { return [pscustomobject]@{ Ok = $true; Detail = "HTTP 200 doctype html" } }
    return [pscustomobject]@{ Ok = $false; Detail = "HTTP $($resp.StatusCode)" }
}

Invoke-ReadinessCheck -Id "frontend-proxy-health" -Attempts 10 -DelaySeconds 2 -Check {
    $h = Invoke-RestMethod -Uri "http://localhost:5173/v1/health" -TimeoutSec 4
    if ($h.status -eq "UP") { return [pscustomobject]@{ Ok = $true; Detail = "same-origin nginx proxy /v1/health -> UP" } }
    return [pscustomobject]@{ Ok = $false; Detail = "status=$($h.status)" }
}

Invoke-ReadinessCheck -Id "frontend-spa-fallback" -Attempts 5 -DelaySeconds 2 -Check {
    $resp = Invoke-WebRequest -Uri "http://localhost:5173/dashboard/overview" -TimeoutSec 4 -UseBasicParsing
    if ($resp.StatusCode -eq 200 -and $resp.Content -match '<!doctype html') { return [pscustomobject]@{ Ok = $true; Detail = "SPA deep-link returns index.html (HTTP 200)" } }
    return [pscustomobject]@{ Ok = $false; Detail = "HTTP $($resp.StatusCode)" }
}

Invoke-ReadinessCheck -Id "frontend-actuator-isolation" -Attempts 5 -DelaySeconds 2 -Check {
    $resp = Invoke-WebRequest -Uri "http://localhost:5173/actuator/prometheus" -TimeoutSec 4 -UseBasicParsing
    $isHtml = ($resp.Content -match '<!doctype html')
    $leaksMetrics = ($resp.Content -match 'payonce_')
    if ($resp.StatusCode -eq 200 -and $isHtml -and -not $leaksMetrics) { return [pscustomobject]@{ Ok = $true; Detail = "actuator path is not proxied; SPA fallback returned HTML without metrics" } }
    return [pscustomobject]@{ Ok = $false; Detail = "status=$($resp.StatusCode) html=$isHtml leaksMetrics=$leaksMetrics" }
}

Invoke-ReadinessCheck -Id "frontend-security-headers" -Attempts 5 -DelaySeconds 2 -Check {
    $resp = Invoke-WebRequest -Uri "http://localhost:5173/" -TimeoutSec 4 -UseBasicParsing
    $hdrs = $resp.Headers
    $csp = [string]($hdrs["Content-Security-Policy"] -join ",")
    $nosniff = [string]($hdrs["X-Content-Type-Options"] -join ",")
    $frame = [string]($hdrs["X-Frame-Options"] -join ",")
    $referrer = [string]($hdrs["Referrer-Policy"] -join ",")
    $ok = ($csp -match "default-src 'self'") -and ($csp -match 'frame-ancestors ''none''') -and ($nosniff -eq "nosniff") -and ($frame -eq "DENY") -and ($referrer -ne "")
    if ($ok) { return [pscustomobject]@{ Ok = $true; Detail = "CSP, X-Content-Type-Options=nosniff, X-Frame-Options=DENY, Referrer-Policy present" } }
    return [pscustomobject]@{ Ok = $false; Detail = "csp=[$csp] nosniff=[$nosniff] frame=[$frame] referrer=[$referrer]" }
}

Invoke-ReadinessCheck -Id "prometheus-readiness" -Attempts 20 -DelaySeconds 2 -Check {
    $healthy = Invoke-RestMethod -Uri "http://localhost:9090/-/healthy" -TimeoutSec 4
    if ([string]$healthy -match 'Healthy') {
        $q = [uri]::EscapeDataString('up{job="payonce-backend"}')
        $resp = Invoke-RestMethod -Uri "http://localhost:9090/api/v1/query?query=$q" -TimeoutSec 5
        $up = $null
        if ($resp.status -eq "success" -and $resp.data.result.Count -gt 0) {
            $up = [string]$resp.data.result[0].value[1]
        }
        if ($up -eq "1") { return [pscustomobject]@{ Ok = $true; Detail = "prometheus healthy; payonce-backend target up=1 (scraped via backend:8080 with token)" } }
        return [pscustomobject]@{ Ok = $false; Detail = "prometheus healthy but payonce-backend target up=$up" }
    }
    return [pscustomobject]@{ Ok = $false; Detail = "unexpected health response: $healthy" }
}

Invoke-ReadinessCheck -Id "prometheus-auth" -Attempts 5 -DelaySeconds 2 -Check {
    $tokenOut = & docker exec payonce-backend printenv PAYONCE_PROMETHEUS_TOKEN 2>$null
    $token = if ($tokenOut) { ([string]($tokenOut -join "")).Trim() } else { "dev-prometheus-scrape-token-change-me" }
    $noAuth = Get-HttpResponse -Url "http://localhost:8080/actuator/prometheus"
    $wrong = Get-HttpResponse -Url "http://localhost:8080/actuator/prometheus" -Headers @{ "X-Prometheus-Token" = "invalid-token" }
    $good = Get-HttpResponse -Url "http://localhost:8080/actuator/prometheus" -Headers @{ "X-Prometheus-Token" = $token }
    $hasMetric = ($good.Content -match 'payonce_')
    if ($noAuth.Status -eq 401 -and $wrong.Status -eq 401 -and $good.Status -eq 200 -and $hasMetric) {
        return [pscustomobject]@{ Ok = $true; Detail = "no-token=401 wrong-token=401 valid-token=200 with payonce_ metrics" }
    }
    return [pscustomobject]@{ Ok = $false; Detail = "no-token=$($noAuth.Status) wrong-token=$($wrong.Status) valid-token=$($good.Status) hasMetric=$hasMetric" }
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

# Verify running container publications are loopback only, not just the Compose source.
try {
    $psJson = (& docker ps --format '{{json .}}' | Out-String)
    $rows = @()
    foreach ($line in ($psJson -split "`r?`n")) {
        if ($line.Trim()) { $rows += ($line | ConvertFrom-Json) }
    }
    $payonceRows = @($rows | Where-Object { $_.Names -match '^payonce-' })
    $badPorts = @()
    foreach ($row in $payonceRows) {
        if ($row.Ports) {
            foreach ($segment in ($row.Ports -split ',')) {
                $seg = $segment.Trim()
                if ($seg -match '->') {
                    if ($seg -notmatch '^127\.0\.0\.1:') { $badPorts += "$($row.Names):$seg" }
                }
            }
        }
    }
    if ($payonceRows.Count -ge 8 -and $badPorts.Count -eq 0) {
        $defaultLoopback = $script:gateResults | Where-Object { $_.id -eq "compose-loopback-bindings" } | Select-Object -First 1
        $detail = "running payonce containers=$($payonceRows.Count); all published ports prefixed 127.0.0.1; compose source bound loopback too"
        if ($defaultLoopback -and $defaultLoopback.status -eq "PASS") {
            $defaultLoopback.detail = $defaultLoopback.detail + "; " + $detail
        } else {
            Add-DirectResult -Id "compose-loopback-bindings" -Kind "STATIC" -Status "PASS" -Detail $detail
        }
    } else {
        Add-DirectResult -Id "compose-loopback-bindings" -Kind "STATIC" -Status "FAIL" -Detail ("running payonce containers=$($payonceRows.Count) nonLoopback=[" + ($badPorts -join "; ") + "]")
    }
} catch {
    Add-DirectResult -Id "compose-loopback-bindings" -Kind "STATIC" -Status "FAIL" -Detail ("running port check failed: " + $_.Exception.Message)
}

# ---------------------------------------------------------------------------
# 5. Live containerized runtime verification (functional, refund, restart)
# ---------------------------------------------------------------------------
$readinessFailures = @($script:gateResults | Where-Object { $_.kind -eq "READINESS" -and $_.status -ne "PASS" })
$runtimeJsonPath = Join-Path $repoRoot "results\phase9-runtime-verification.json"
$runtimeStart = Get-Date
if ($readinessFailures.Count -gt 0) {
    $failedIds = ($readinessFailures | ForEach-Object { $_.id }) -join ", "
    foreach ($sid in $runtimeScenarioIds) {
        Add-GateResult -Id ("runtime-" + $sid) -Kind "LIVE_TEST" -Mandatory $true -Status "NOT TESTED" -Detail "Skipped because service readiness failed: $failedIds"
    }
    Add-GateResult -Id "playwright-e2e" -Kind "LIVE_TEST" -Mandatory $true -Status "NOT TESTED" -Detail "Skipped because service readiness failed: $failedIds"
    Add-GateResult -Id "phase8-live-experiments" -Kind "LIVE_TEST" -Mandatory $true -Status "NOT TESTED" -Detail "Skipped because service readiness failed: $failedIds"
    Add-GateResult -Id "performance-verification" -Kind "LIVE_TEST" -Mandatory $true -Status "NOT TESTED" -Detail "Skipped because service readiness failed: $failedIds"
    Add-GateResult -Id "tempo-traces" -Kind "LIVE_TEST" -Mandatory $true -Status "NOT TESTED" -Detail "Skipped because service readiness failed: $failedIds"
} else {
    $runtimeBody = @'
$ErrorActionPreference = 'Continue'
& powershell.exe -NoProfile -ExecutionPolicy Bypass -File '__REPO_ROOT__\scripts\verify-phase9-runtime.ps1' -OutputFile '__REPO_ROOT__\results\phase9-runtime-verification.json'
exit $LASTEXITCODE
'@.Replace("__REPO_ROOT__", $repoRoot)
    $runtimeResult = Invoke-BoundedCommand -Name "runtime" -ScriptBody $runtimeBody -TimeoutSeconds 1800
    $runtimeParsed = $null
    $runtimeError = ""
    if ($runtimeResult.TimedOut) {
        $runtimeError = "runtime verification timed out after 1800s"
    } elseif (Test-Path $runtimeJsonPath) {
        try {
            $candidate = Get-Content $runtimeJsonPath -Raw | ConvertFrom-Json
            $generated = [datetime]::Parse([string]$candidate.generatedAt).ToLocalTime()
            if ($generated -ge $runtimeStart.AddSeconds(-5)) { $runtimeParsed = $candidate }
            else { $runtimeError = "runtime results file is stale (generatedAt=$($candidate.generatedAt))" }
        } catch {
            $runtimeError = "runtime results parse failed: " + $_.Exception.Message
        }
    } else {
        $runtimeError = "runtime results file missing; exit=$($runtimeResult.ExitCode); " + (Get-TailText $runtimeResult.Output 600)
    }

    foreach ($sid in $runtimeScenarioIds) {
        $gateId = "runtime-" + $sid
        if ($runtimeParsed) {
            $match = @($runtimeParsed.checks | Where-Object { $_.id -eq $sid }) | Select-Object -First 1
            if ($match) {
                Add-GateResult -Id $gateId -Kind "LIVE_TEST" -Mandatory $true -Status ([string]$match.status).ToUpperInvariant() -Detail ("runId=$($runtimeParsed.runId) " + [string]$match.detail)
            } else {
                Add-GateResult -Id $gateId -Kind "LIVE_TEST" -Mandatory $true -Status "FAIL" -Detail "runtime results missing scenario '$sid'"
            }
        } else {
            Add-GateResult -Id $gateId -Kind "LIVE_TEST" -Mandatory $true -Status "FAIL" -Detail ("runtime verification failed: $runtimeError")
        }
    }

    # Space direct-backend checkout rate-limit windows between live suites; never weaken limits.
    Write-Host "Waiting 61s for the checkout rate-limit window before performance run..."
    Start-Sleep -Seconds 61

    $perfBody = @'
$ErrorActionPreference = 'Continue'
& powershell.exe -NoProfile -ExecutionPolicy Bypass -File '__REPO_ROOT__\scripts\perf-phase9.ps1' -OutputFile '__REPO_ROOT__\results\phase9-performance.json'
exit $LASTEXITCODE
'@.Replace("__REPO_ROOT__", $repoRoot)
    Invoke-CommandCheck -Id "performance-verification" -ScriptBody $perfBody -TimeoutSeconds 1500 -Evaluate {
        param($r)
        if ($r.TimedOut) { return [pscustomobject]@{ Status = "FAIL"; Detail = "Timed out after 1500s" } }
        $m = [regex]::Match($r.Output, 'PERF_PHASE9_RESULT=(PASS|FAIL)')
        $perfPath = Join-Path $repoRoot "results\phase9-performance.json"
        $summary = ""
        if (Test-Path $perfPath) {
            try {
                $p = Get-Content $perfPath -Raw | ConvertFrom-Json
                $summary = "orders=$($p.result.paidOrders)/$($p.configuration.orders) totalSeconds=$($p.result.totalSeconds) orderCreateP50=$($p.latencyMs.orderCreate.p50Ms)ms orderCreateP95=$($p.latencyMs.orderCreate.p95Ms)ms attemptP50=$($p.latencyMs.attemptSubmit.p50Ms)ms attemptP95=$($p.latencyMs.attemptSubmit.p95Ms)ms completionP50=$($p.latencyMs.paymentCompletion.p50Ms)ms completionP95=$($p.latencyMs.paymentCompletion.p95Ms)ms proxyHealthP50=$($p.latencyMs.frontendProxyHealth.p50Ms)ms proxyHealthP95=$($p.latencyMs.frontendProxyHealth.p95Ms)ms (sequential local Docker Desktop smoke measurement, not a capacity claim)"
            } catch {}
        }
        if ($r.ExitCode -eq 0 -and $m.Success -and $m.Groups[1].Value -eq "PASS" -and $summary) {
            return [pscustomobject]@{ Status = "PASS"; Detail = $summary }
        }
        return [pscustomobject]@{ Status = "FAIL"; Detail = ("exit=$($r.ExitCode); " + (Get-TailText $r.Output 800)) }
    }

    # Space the Playwright checkout flows from the performance run's checkout window.
    Write-Host "Waiting 61s for the checkout rate-limit window before Playwright..."
    Start-Sleep -Seconds 61

    $playwrightBody = @'
$ErrorActionPreference = 'Continue'
Set-Location '__REPO_ROOT__\frontend'
& npx.cmd playwright test --reporter=list
exit $LASTEXITCODE
'@.Replace("__REPO_ROOT__", $repoRoot)
    Invoke-CommandCheck -Id "playwright-e2e" -ScriptBody $playwrightBody -TimeoutSeconds 1200 -Evaluate {
        param($r)
        if ($r.TimedOut) { return [pscustomobject]@{ Status = "FAIL"; Detail = "Timed out after 1200s" } }
        $passedMatch = [regex]::Match($r.Output, '(\d+)\s+passed')
        $failedMatch = [regex]::Match($r.Output, '(\d+)\s+failed')
        $skippedMatch = [regex]::Match($r.Output, '(\d+)\s+skipped')
        $passed = if ($passedMatch.Success) { [int]$passedMatch.Groups[1].Value } else { 0 }
        $failed = if ($failedMatch.Success) { [int]$failedMatch.Groups[1].Value } else { 0 }
        $skipped = if ($skippedMatch.Success) { [int]$skippedMatch.Groups[1].Value } else { 0 }
        $detail = "exit=$($r.ExitCode); passed=$passed failed=$failed skipped=$skipped (minimum=$minimumPlaywrightTests; executed against containerized frontend at localhost:5173)"
        if ($r.ExitCode -eq 0 -and $failed -eq 0 -and $skipped -eq 0 -and $passed -ge $minimumPlaywrightTests) {
            return [pscustomobject]@{ Status = "PASS"; Detail = $detail }
        }
        return [pscustomobject]@{ Status = "FAIL"; Detail = $detail + "; " + (Get-TailText $r.Output) }
    }

    # Second spacing window before direct-backend live experiments.
    Write-Host "Waiting 61s for the checkout rate-limit window before live experiments..."
    Start-Sleep -Seconds 61

    $experimentsBody = @'
$ErrorActionPreference = 'Continue'
& powershell.exe -NoProfile -ExecutionPolicy Bypass -File '__REPO_ROOT__\scripts\run-phase8-experiments.ps1'
exit $LASTEXITCODE
'@.Replace("__REPO_ROOT__", $repoRoot)
    Invoke-CommandCheck -Id "phase8-live-experiments" -ScriptBody $experimentsBody -TimeoutSeconds 1200 -Evaluate {
        param($r)
        if ($r.TimedOut) { return [pscustomobject]@{ Status = "FAIL"; Detail = "Timed out after 1200s" } }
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

    Invoke-ReadinessCheck -Id "tempo-traces" -Attempts 10 -DelaySeconds 2 -Check {
        $search = Invoke-RestMethod -Uri "http://localhost:3200/api/search?limit=5" -TimeoutSec 6
        $count = if ($search.traces) { @($search.traces).Count } else { 0 }
        $latest = if ($count -gt 0) { [string]$search.traces[0].traceID } else { "none" }
        if ($count -gt 0) { return [pscustomobject]@{ Ok = $true; Detail = "Tempo returned $count trace(s); latestTraceId=$latest" } }
        return [pscustomobject]@{ Ok = $false; Detail = "Tempo returned no traces" }
    }
}

# ---------------------------------------------------------------------------
# 6. Data preservation and migration checks (read-only)
# ---------------------------------------------------------------------------
try {
    $volNames = @("payonce_pgdata", "payonce_mockdata", "payonce_promdata", "payonce_grafanadata")
    $volOut = (& docker volume inspect @volNames --format '{{.Name}}' 2>&1 | Out-String).Trim()
    $volExit = $LASTEXITCODE
    $ordersCount = (& docker exec payonce-postgres psql -U payonce -d payonce -v ON_ERROR_STOP=1 -t -A -c "SELECT COUNT(*) FROM orders" 2>&1 | Out-String).Trim()
    $ledger = (& docker exec payonce-mock-processor ls -l /data/mock_ledger.db 2>&1 | Out-String).Trim()
    $ok = ($volExit -eq 0 -and $ordersCount -match '^\d+$' -and [int]$ordersCount -gt 0 -and $ledger -match 'mock_ledger\.db')
    $detail = "volumes=[$($volOut -replace '\s+', ',')] postgresOrders=$ordersCount mockLedgerPresent=$($ledger -match 'mock_ledger\.db')"
    if ($ok) { Add-DirectResult -Id "container-data-preserved" -Kind "DATA" -Status "PASS" -Detail $detail }
    else { Add-DirectResult -Id "container-data-preserved" -Kind "DATA" -Status "FAIL" -Detail $detail }
} catch {
    Add-DirectResult -Id "container-data-preserved" -Kind "DATA" -Status "FAIL" -Detail $_.Exception.Message
}

try {
    $countsRaw = (& docker exec payonce-postgres psql -U payonce -d payonce -v ON_ERROR_STOP=1 -t -A -c "SELECT COALESCE(string_agg(status || '=' || cnt, ', ' ORDER BY status), '') FROM (SELECT status, COUNT(*)::text AS cnt FROM financial_reconciliation_findings GROUP BY status) s" 2>&1 | Out-String).Trim()
    $open = 0
    $resolved = 0
    foreach ($part in ($countsRaw -split ',')) {
        $kv = $part.Trim() -split '='
        if ($kv.Count -eq 2) {
            if ($kv[0] -eq "OPEN") { $open = [int]$kv[1] }
            if ($kv[0] -eq "RESOLVED") { $resolved = [int]$kv[1] }
        }
    }
    $dupCount = (& docker exec payonce-postgres psql -U payonce -d payonce -v ON_ERROR_STOP=1 -t -A -c "SELECT COUNT(*) FROM (SELECT entity_type, entity_id, classification FROM financial_reconciliation_findings WHERE status IN ('OPEN','RECOVERING','MANUAL_REVIEW') GROUP BY entity_type, entity_id, classification HAVING COUNT(*) > 1) d" 2>&1 | Out-String).Trim()
    $ok = ($open -ge 153 -and $resolved -ge 14 -and $dupCount -eq "0")
    $detail = "counts=[$countsRaw] OPEN=$open RESOLVED=$resolved activeDuplicateFindings=$dupCount (historical baseline >=153 OPEN / >=14 RESOLVED preserved; active uniqueness per V11 entity_type/entity_id/classification partial index; gate harness does not edit/delete findings)"
    if ($ok) { Add-DirectResult -Id "reconciliation-findings-preserved" -Kind "DATA" -Status "PASS" -Detail $detail }
    else { Add-DirectResult -Id "reconciliation-findings-preserved" -Kind "DATA" -Status "FAIL" -Detail $detail }
} catch {
    Add-DirectResult -Id "reconciliation-findings-preserved" -Kind "DATA" -Status "FAIL" -Detail $_.Exception.Message
}

try {
    $flywayRaw = (& docker exec payonce-postgres psql -U payonce -d payonce -v ON_ERROR_STOP=1 -t -A -c "SELECT version FROM flyway_schema_history WHERE success = true ORDER BY installed_rank DESC LIMIT 1" 2>&1 | Out-String).Trim()
    $flyCount = (& docker exec payonce-postgres psql -U payonce -d payonce -v ON_ERROR_STOP=1 -t -A -c "SELECT COUNT(*) FROM flyway_schema_history WHERE success = true" 2>&1 | Out-String).Trim()
    if ($flywayRaw -eq "14" -and [int]$flyCount -ge 14) {
        Add-DirectResult -Id "flyway-schema-version" -Kind "DATA" -Status "PASS" -Detail "latest successful Flyway version=14, applied=$flyCount"
    } else {
        Add-DirectResult -Id "flyway-schema-version" -Kind "DATA" -Status "FAIL" -Detail "latest=$flywayRaw applied=$flyCount"
    }
} catch {
    Add-DirectResult -Id "flyway-schema-version" -Kind "DATA" -Status "FAIL" -Detail $_.Exception.Message
}

$historicalEvidence = @(
    [pscustomobject]@{ id = "EXP-05"; source = "HISTORICAL"; status = "NOT TESTED"; detail = "Recorded in docs/phase8-completion-checklist.md and simulation/results/e6_phase4_results.json; simulation benchmark was not re-executed by this gate." },
    [pscustomobject]@{ id = "EXP-06"; source = "HISTORICAL"; status = "NOT TESTED"; detail = "Recorded in docs/phase8-completion-checklist.md; refund response-loss benchmark was not re-executed by this gate." },
    [pscustomobject]@{ id = "EXP-08"; source = "HISTORICAL"; status = "NOT TESTED"; detail = "Recorded in docs/phase8-completion-checklist.md; telemetry outage experiment was not re-executed by this gate (requires stopping Tempo)." },
    [pscustomobject]@{ id = "EXP-09-alert-lifecycle"; source = "HISTORICAL"; status = "NOT TESTED"; detail = "Raw evidence file docs/evidence/phase8/exp09-recovered.json is absent from the working tree (preserved in git stash); live rule count is re-checked by phase8-live-experiments." },
    [pscustomobject]@{ id = "GRAFANA-DASHBOARDS"; source = "HISTORICAL"; status = "NOT TESTED"; detail = "Four dashboard screenshots were historically verified; screenshots were not re-verified by this gate. Container health is checked." },
    [pscustomobject]@{ id = "GITHUB-ACTIONS-REMOTE"; source = "PENDING_OWNER"; status = "NOT TESTED"; detail = ".github/workflows/ci.yml is present and statically checked, but the workflow has not been executed on GitHub from this environment." },
    [pscustomobject]@{ id = "PUBLIC-DEPLOYMENT"; source = "PENDING_OWNER"; status = "NOT TESTED"; detail = "No public host, DNS name, TLS certificate or rotated production secrets were configured; deployment documentation only." },
    [pscustomobject]@{ id = "CONTAINER-SECRET-SCANNING"; source = "PENDING_OWNER"; status = "NOT TESTED"; detail = "trivy, gitleaks, hadolint and Docker Scout were not installed in the verification environment; no CVE or secret-scan PASS is claimed." }
)

$evaluation = Get-GateEvaluation -Results $script:gateResults -MandatoryIds $mandatoryCheckIds
Write-Host ""
Write-Host "=== Historical / owner-pending evidence (NOT current executions; does not count toward PASS) ==="
$historicalEvidence | Select-Object id, source, status, detail | Format-Table -AutoSize -Wrap
Write-Host ""
Write-GateEvaluationOutput -Evaluation $evaluation

$outputObject = [pscustomobject]@{
    generatedAt = (Get-Date).ToString("o")
    branch = $branch
    commit = $commit
    overallStatus = $evaluation.OverallStatus
    mandatoryChecks = $mandatoryCheckIds
    mandatoryCheckCount = $mandatoryCheckIds.Count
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



