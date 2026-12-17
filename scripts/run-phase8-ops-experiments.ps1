$ErrorActionPreference = "Stop"
$backendUrl = "http://localhost:8080"
$promUrl = "http://localhost:9090"
$tempoUrl = "http://localhost:3200"

$expEmail = "ops-" + [guid]::NewGuid().ToString().Substring(0,8) + "@payonce.local"
$auth = Invoke-RestMethod -Uri "$backendUrl/v1/auth/register" -Method Post -ContentType "application/json" `
    -Body (@{ email = $expEmail; password = "OpsPassword123!"; fullName = "Ops User"; merchantName = "Ops Merchant" } | ConvertTo-Json)
$jwt = $auth.accessToken

function Pay-Order {
    param([string]$Mode)
    $idem = [guid]::NewGuid().ToString()
    $order = Invoke-RestMethod -Uri "$backendUrl/v1/orders" -Method Post -ContentType "application/json" `
        -Headers @{ "Authorization" = "Bearer $jwt"; "Idempotency-Key" = $idem } `
        -Body (@{ stallId = "stall-ops"; amountPaise = 10000; currency = "INR" } | ConvertTo-Json)
    $attIdem = [guid]::NewGuid().ToString()
    Invoke-RestMethod -Uri "$backendUrl/v1/orders/$($order.orderId)/attempts" -Method Post -ContentType "application/json" `
        -Headers @{ "Authorization" = "Bearer $jwt"; "Idempotency-Key" = $attIdem } `
        -Body (@{ simulateMode = $Mode } | ConvertTo-Json) | Out-Null
    for ($i = 0; $i -lt 10; $i++) {
        Start-Sleep -Seconds 2
        $o = Invoke-RestMethod -Uri "$backendUrl/v1/orders/$($order.orderId)" -Headers @{ "Authorization" = "Bearer $jwt" }
        if ($o.status -eq "PAID" -or $o.status -eq "FAILED") { return $o }
    }
    return $null
}

$results = @()

# EXP-08: Tempo unavailable
$exp08Status = "FAIL"
$exp08Detail = ""
try {
    docker stop payonce-tempo | Out-Null
    $o08 = Pay-Order -Mode "SUCCESS"
    $exp08Status = if ($o08 -and $o08.status -eq "PAID") { "PASS" } else { "FAIL" }
    $exp08Detail = "orderId=$($o08.orderId) status=$($o08.status) tempoStopped=true"
} finally {
    docker start payonce-tempo | Out-Null
    for ($i = 0; $i -lt 15; $i++) {
        try { $r = Invoke-RestMethod "$tempoUrl/ready" -TimeoutSec 2; if ($r -match "ready") { break } } catch {}
        Start-Sleep -Seconds 1
    }
}
$results += [pscustomobject]@{ ID = "EXP-08"; Status = $exp08Status; Detail = $exp08Detail }

# EXP-09: Alert rules & active alerts state
$rulesResp = Invoke-RestMethod "$promUrl/api/v1/rules"
$alertsResp = Invoke-RestMethod "$promUrl/api/v1/alerts"
$ruleCount = ($rulesResp.data.groups | ForEach-Object { $_.rules.Count } | Measure-Object -Sum).Sum
$firingCount = ($alertsResp.data.alerts | Where-Object { $_.state -eq "firing" }).Count
$results += [pscustomobject]@{ ID = "EXP-09"; Status = if ($ruleCount -gt 0) { "PASS" } else { "FAIL" } ; Detail = "rules=$ruleCount firing=$firingCount" }

# EXP-14: Snapshot freshness & exported gauge
$snapResp = Invoke-RestMethod "$promUrl/api/v1/query?query=payonce_outbox_pending"
$snapVal = if ($snapResp.data.result.Count -gt 0) { [double]$snapResp.data.result[0].value[1] } else { -1 }
$results += [pscustomobject]@{ ID = "EXP-14"; Status = if ($snapVal -ge 0) { "PASS" } else { "FAIL" }; Detail = "payonce_outbox_pending=$snapVal" }

# TRACE: Fresh payment after Tempo restore + inspect spans
$oTrace = Pay-Order -Mode "SUCCESS"
Start-Sleep -Seconds 3
$tempoSearch = Invoke-RestMethod "$tempoUrl/api/search?limit=5"
$traceId = if ($tempoSearch.traces.Count -gt 0) { $tempoSearch.traces[0].traceID } else { "none" }
$svcs = @()
if ($traceId -ne "none") {
    $tObj = Invoke-RestMethod "$tempoUrl/api/traces/$traceId"
    foreach ($b in $tObj.batches) {
        foreach ($a in $b.resource.attributes) {
            if ($a.key -eq "service.name") { $svcs += $a.value.stringValue }
        }
    }
}
$svcList = ($svcs | Select-Object -Unique) -join ","
$results += [pscustomobject]@{ ID = "TRACE"; Status = if ($traceId -ne "none" -and $svcList.Length -gt 0) { "PASS" } else { "FAIL" }; Detail = "orderId=$($oTrace.orderId) traceId=$traceId services=$svcList" }

$results | Format-Table -AutoSize
