param(
    [string]$ResultsJsonPath = ""
)

$ErrorActionPreference = "Stop"
$backendUrl = "http://localhost:8080"
$promUrl = "http://localhost:9090"
$tempoUrl = "http://localhost:3200"
$results = @()

function Set-Result {
    param([string]$Id, [string]$Name, [string]$Status, [string]$Detail)
    $script:results = @($script:results | Where-Object { $_.ID -ne $Id })
    $script:results += [pscustomobject]@{ ID = $Id; Name = $Name; Status = $Status; Detail = $Detail }
}

$expEmail = "ops-" + [guid]::NewGuid().ToString().Substring(0,8) + "@payonce.local"
$jwt = $null
$setupError = $null
try {
    $auth = Invoke-RestMethod -Uri "$backendUrl/v1/auth/register" -Method Post -ContentType "application/json" `
        -Body (@{ email = $expEmail; password = "OpsPassword123!"; fullName = "Ops User"; merchantName = "Ops Merchant" } | ConvertTo-Json) -TimeoutSec 15
    $jwt = $auth.accessToken
} catch {
    $setupError = $_.Exception.Message
}

function Pay-Order {
    param([string]$Mode)
    $idem = [guid]::NewGuid().ToString()
    $order = Invoke-RestMethod -Uri "$backendUrl/v1/orders" -Method Post -ContentType "application/json" `
        -Headers @{ "Authorization" = "Bearer $jwt"; "Idempotency-Key" = $idem } `
        -Body (@{ stallId = "stall-ops"; amountPaise = 10000; currency = "INR" } | ConvertTo-Json) -TimeoutSec 15
    $attIdem = [guid]::NewGuid().ToString()
    Invoke-RestMethod -Uri "$backendUrl/v1/orders/$($order.orderId)/attempts" -Method Post -ContentType "application/json" `
        -Headers @{ "Authorization" = "Bearer $jwt"; "Idempotency-Key" = $attIdem } `
        -Body (@{ simulateMode = $Mode } | ConvertTo-Json) -TimeoutSec 15 | Out-Null
    for ($i = 0; $i -lt 10; $i++) {
        Start-Sleep -Seconds 2
        $o = Invoke-RestMethod -Uri "$backendUrl/v1/orders/$($order.orderId)" -Headers @{ "Authorization" = "Bearer $jwt" } -TimeoutSec 10
        if ($o.status -eq "PAID" -or $o.status -eq "FAILED") { return $o }
    }
    return $null
}

if (-not $jwt) {
    Set-Result -Id "EXP-08" -Name "Telemetry outage tolerance" -Status "FAIL" -Detail "Setup failed: $setupError"
    Set-Result -Id "EXP-09" -Name "Alert rules & state" -Status "FAIL" -Detail "Setup failed: $setupError"
    Set-Result -Id "EXP-14" -Name "Snapshot freshness" -Status "FAIL" -Detail "Setup failed: $setupError"
    Set-Result -Id "TRACE" -Name "Fresh trace inspection" -Status "FAIL" -Detail "Setup failed: $setupError"
} else {
    # EXP-08: Tempo unavailable
    try {
        docker stop payonce-tempo -Timeout 15 | Out-Null
        $o08 = $null
        try { $o08 = Pay-Order -Mode "SUCCESS" } finally {
            docker start payonce-tempo | Out-Null
            $tempoBack = $false
            for ($i = 0; $i -lt 15; $i++) {
                try {
                    $r = Invoke-RestMethod "$tempoUrl/ready" -TimeoutSec 2
                    if ([string]$r -match "ready") { $tempoBack = $true; break }
                } catch {}
                Start-Sleep -Seconds 1
            }
        }
        $ok08 = ($null -ne $o08 -and $o08.status -eq "PAID" -and $tempoBack)
        Set-Result -Id "EXP-08" -Name "Telemetry outage tolerance" `
            -Status $(if ($ok08) { "PASS" } else { "FAIL" }) `
            -Detail "orderId=$($o08.orderId) status=$($o08.status) tempoRestored=$tempoBack"
    } catch {
        Set-Result -Id "EXP-08" -Name "Telemetry outage tolerance" -Status "FAIL" -Detail $_.Exception.Message
    }

    # EXP-09: Alert rules & active alerts state
    try {
        $rulesResp = Invoke-RestMethod "$promUrl/api/v1/rules" -TimeoutSec 10
        $alertsResp = Invoke-RestMethod "$promUrl/api/v1/alerts" -TimeoutSec 10
        $ruleCount = ($rulesResp.data.groups | ForEach-Object { $_.rules.Count } | Measure-Object -Sum).Sum
        $firingCount = @($alertsResp.data.alerts | Where-Object { $_.state -eq "firing" }).Count
        Set-Result -Id "EXP-09" -Name "Alert rules & state" `
            -Status $(if ($ruleCount -ge 5) { "PASS" } else { "FAIL" }) `
            -Detail "rules=$ruleCount firing=$firingCount expectedRules>=5"
    } catch {
        Set-Result -Id "EXP-09" -Name "Alert rules & state" -Status "FAIL" -Detail $_.Exception.Message
    }

    # EXP-14: Snapshot freshness & exported gauge
    try {
        $snapResp = Invoke-RestMethod "$promUrl/api/v1/query?query=payonce_outbox_pending" -TimeoutSec 10
        $snapVal = if ($snapResp.data.result.Count -gt 0) { [double]$snapResp.data.result[0].value[1] } else { -1 }
        Set-Result -Id "EXP-14" -Name "Snapshot freshness" `
            -Status $(if ($snapVal -ge 0) { "PASS" } else { "FAIL" }) `
            -Detail "payonce_outbox_pending=$snapVal"
    } catch {
        Set-Result -Id "EXP-14" -Name "Snapshot freshness" -Status "FAIL" -Detail $_.Exception.Message
    }

    # TRACE: Fresh payment after Tempo restore + inspect spans
    try {
        $oTrace = Pay-Order -Mode "SUCCESS"
        Start-Sleep -Seconds 3
        $tempoSearch = Invoke-RestMethod "$tempoUrl/api/search?limit=5" -TimeoutSec 10
        $traceId = if ($tempoSearch.traces -and @($tempoSearch.traces).Count -gt 0) { $tempoSearch.traces[0].traceID } else { "none" }
        $svcs = @()
        if ($traceId -ne "none") {
            $tObj = Invoke-RestMethod "$tempoUrl/api/traces/$traceId" -TimeoutSec 10
            foreach ($b in $tObj.batches) {
                foreach ($a in $b.resource.attributes) {
                    if ($a.key -eq "service.name") { $svcs += $a.value.stringValue }
                }
            }
        }
        $svcList = ($svcs | Select-Object -Unique) -join ","
        Set-Result -Id "TRACE" -Name "Fresh trace inspection" `
            -Status $(if ($traceId -ne "none" -and $svcs.Count -gt 0) { "PASS" } else { "FAIL" }) `
            -Detail "orderId=$($oTrace.orderId) traceId=$traceId services=$svcList"
    } catch {
        Set-Result -Id "TRACE" -Name "Fresh trace inspection" -Status "FAIL" -Detail $_.Exception.Message
    }
}

$expectedIds = @("EXP-08", "EXP-09", "EXP-14", "TRACE")
$ordered = @()
foreach ($id in $expectedIds) {
    if (-not ($results | Where-Object { $_.ID -eq $id })) {
        Set-Result -Id $id -Name $id -Status "FAIL" -Detail "NOT TESTED: mandatory result missing"
    }
    $ordered += @($results | Where-Object { $_.ID -eq $id } | Select-Object -First 1)
}

$ordered | Format-Table -AutoSize
$failCount = @($ordered | Where-Object { $_.Status -ne "PASS" }).Count
if ($ResultsJsonPath) {
    $ordered | ConvertTo-Json -Depth 4 | Set-Content -Path $ResultsJsonPath -Encoding UTF8
}
if ($failCount -gt 0) { exit 1 }
exit 0
