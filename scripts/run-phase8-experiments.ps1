$ErrorActionPreference = "Stop"
$backendUrl = "http://localhost:8080"
$processorUrl = "http://localhost:8090"
$promUrl = "http://localhost:9090"
$tempoUrl = "http://localhost:3200"
$promToken = if ($env:PAYONCE_PROMETHEUS_TOKEN) { $env:PAYONCE_PROMETHEUS_TOKEN } else { "dev-prometheus-scrape-token-change-me" }

function Get-PromMetricValue {
    param([string]$MetricName)
    try {
        $resp = Invoke-RestMethod -Uri "$promUrl/api/v1/query?query=sum($MetricName)"
        if ($resp.status -eq "success" -and $resp.data.result.Count -gt 0) {
            return [double]$resp.data.result[0].value[1]
        }
        return $null
    } catch {
        return -1.0
    }
}

$expEmail = "exp-" + [guid]::NewGuid().ToString().Substring(0,8) + "@payonce.local"
$regBody = @{
    email = $expEmail
    password = "ExpPassword123!"
    fullName = "Exp User"
    merchantName = "Exp Merchant"
} | ConvertTo-Json
$auth = Invoke-RestMethod -Uri "$backendUrl/v1/auth/register" -Method Post -ContentType "application/json" -Body $regBody
$jwt = $auth.accessToken

function New-DemoOrderAndPay {
    param([string]$SimulateMode, [int]$AmountPaise = 10000)
    $idem = [guid]::NewGuid().ToString()
    $orderBody = @{
        stallId = "stall-exp"
        amountPaise = $AmountPaise
        currency = "INR"
    } | ConvertTo-Json
    $order = Invoke-RestMethod -Uri "$backendUrl/v1/orders" -Method Post -ContentType "application/json" `
        -Headers @{ "Authorization" = "Bearer $jwt"; "Idempotency-Key" = $idem } -Body $orderBody
    $attIdem = [guid]::NewGuid().ToString()
    $payBody = @{
        simulateMode = $SimulateMode
    } | ConvertTo-Json
    $pay = Invoke-RestMethod -Uri "$backendUrl/v1/orders/$($order.orderId)/attempts" -Method Post -ContentType "application/json" `
        -Headers @{ "Authorization" = "Bearer $jwt"; "Idempotency-Key" = $attIdem; "X-Correlation-ID" = "exp-$SimulateMode-$idem" } -Body $payBody
    return @{ order = $order; pay = $pay; corrId = "exp-$SimulateMode-$idem" }
}

$results = @()

# EXP-01: Normal successful payment
$before01 = Get-PromMetricValue "payonce_payments_outcomes_total"
$r01 = New-DemoOrderAndPay -SimulateMode "SUCCESS"
$ord01 = $null
for ($i = 0; $i -lt 10; $i++) {
    Start-Sleep -Seconds 2
    $ord01 = Invoke-RestMethod -Uri "$backendUrl/v1/orders/$($r01.order.orderId)" -Headers @{ "Authorization" = "Bearer $jwt" }
    if ($ord01.status -eq "PAID") { break }
}
$after01 = $before01
for ($i = 0; $i -lt 10; $i++) {
    Start-Sleep -Seconds 2
    $after01 = Get-PromMetricValue "payonce_payments_outcomes_total"
    if ($after01 -gt $before01) { break }
}
$results += [pscustomobject]@{
    ID = "EXP-01"; Name = "Normal successful payment"
    Status = if ($ord01.status -eq "PAID" -and $after01 -gt $before01) { "PASS" } else { "FAIL" }
    Detail = "orderId=$($r01.order.orderId) status=$($ord01.status) metric=$before01->$after01"
}

# EXP-02: DROP response loss recovery
$before02 = Get-PromMetricValue "payonce_payments_outcomes_total"
$r02 = New-DemoOrderAndPay -SimulateMode "DROP"
$ord02 = $null
for ($i = 0; $i -lt 15; $i++) {
    Start-Sleep -Seconds 2
    $ord02 = Invoke-RestMethod -Uri "$backendUrl/v1/orders/$($r02.order.orderId)" -Headers @{ "Authorization" = "Bearer $jwt" }
    if ($ord02.status -eq "PAID") { break }
}
$after02 = Get-PromMetricValue "payonce_payments_outcomes_total"
$results += [pscustomobject]@{
    ID = "EXP-02"; Name = "DROP response loss recovery"
    Status = if ($ord02.status -eq "PAID") { "PASS" } else { "FAIL" }
    Detail = "orderId=$($r02.order.orderId) status=$($ord02.status) metric=$before02->$after02"
}

# EXP-03: SETTLE_SUCCESS
$r03 = New-DemoOrderAndPay -SimulateMode "SETTLE_SUCCESS"
$ord03 = $null
for ($i = 0; $i -lt 15; $i++) {
    Start-Sleep -Seconds 2
    $ord03 = Invoke-RestMethod -Uri "$backendUrl/v1/orders/$($r03.order.orderId)" -Headers @{ "Authorization" = "Bearer $jwt" }
    if ($ord03.status -eq "PAID") { break }
}
$results += [pscustomobject]@{
    ID = "EXP-03"; Name = "SETTLE_SUCCESS"
    Status = if ($ord03.status -eq "PAID") { "PASS" } else { "FAIL" }
    Detail = "orderId=$($r03.order.orderId) status=$($ord03.status)"
}

# EXP-04: SETTLE_FAILURE
$r04 = New-DemoOrderAndPay -SimulateMode "SETTLE_FAILURE"
$ord04 = $null
for ($i = 0; $i -lt 15; $i++) {
    Start-Sleep -Seconds 2
    $ord04 = Invoke-RestMethod -Uri "$backendUrl/v1/orders/$($r04.order.orderId)" -Headers @{ "Authorization" = "Bearer $jwt" }
    if ($ord04.status -eq "FAILED") { break }
}
$results += [pscustomobject]@{
    ID = "EXP-04"; Name = "SETTLE_FAILURE"
    Status = if ($ord04.status -eq "FAILED") { "PASS" } else { "FAIL" }
    Detail = "orderId=$($r04.order.orderId) status=$($ord04.status)"
}

# EXP-07: Rate limiting (hit /v1/auth/login with invalid creds >5 times)
$before07 = Get-PromMetricValue "payonce_security_rate_limit_rejected_total"
$got429 = $false
for ($i = 0; $i -lt 10; $i++) {
    try {
        Invoke-RestMethod -Uri "$backendUrl/v1/auth/login" -Method Post -ContentType "application/json" `
            -Body '{"email":"ratelimit-exp@payonce.local","password":"wrong-password"}' | Out-Null
    } catch {
        if ($_.Exception.Response.StatusCode.value__ -eq 429) {
            $got429 = $true
            break
        }
    }
}
$after07 = $before07
for ($i = 0; $i -lt 10; $i++) {
    Start-Sleep -Seconds 2
    $after07 = Get-PromMetricValue "payonce_security_rate_limit_rejected_total"
    if ($after07 -gt $before07) { break }
}
$results += [pscustomobject]@{
    ID = "EXP-07"; Name = "Rate limiting"
    Status = if ($got429 -and $after07 -gt $before07) { "PASS" } else { "FAIL" }
    Detail = "got429=$got429 metric=$before07->$after07"
}

# EXP-09: Alert rules loaded in Prometheus
$alerts = Invoke-RestMethod -Uri "$promUrl/api/v1/rules"
$ruleCount = ($alerts.data.groups | ForEach-Object { $_.rules.Count } | Measure-Object -Sum).Sum
$results += [pscustomobject]@{
    ID = "EXP-09"; Name = "Alert rules active in Prometheus"
    Status = if ($ruleCount -gt 0) { "PASS" } else { "FAIL" }
    Detail = "ruleCount=$ruleCount"
}

# Tempo trace search
Start-Sleep -Seconds 2
$tempoSearch = Invoke-RestMethod -Uri "$tempoUrl/api/search?limit=5"
$traceCount = if ($tempoSearch.traces) { $tempoSearch.traces.Count } else { 0 }
$firstTraceId = if ($traceCount -gt 0) { $tempoSearch.traces[0].traceID } else { "none" }
$results += [pscustomobject]@{
    ID = "TRACE"; Name = "Tempo trace retrieval"
    Status = if ($traceCount -gt 0) { "PASS" } else { "FAIL" }
    Detail = "tracesFound=$traceCount latestTraceId=$firstTraceId"
}

$results | Format-Table -AutoSize
$failed = ($results | Where-Object { $_.Status -ne "PASS" }).Count
if ($failed -gt 0) { exit 1 }
exit 0
