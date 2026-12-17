param(
    [string]$ResultsJsonPath = ""
)

$ErrorActionPreference = "Stop"
$backendUrl = "http://localhost:8080"
$processorUrl = "http://localhost:8090"
$promUrl = "http://localhost:9090"
$tempoUrl = "http://localhost:3200"
$expectedIds = @("EXP-01", "EXP-02", "EXP-03", "EXP-04", "EXP-07", "EXP-09", "TRACE")
$results = @()

function Set-ExperimentResult {
    param(
        [string]$Id,
        [string]$Name,
        [string]$Status,
        [string]$Detail
    )
    $script:results = @($script:results | Where-Object { $_.ID -ne $Id })
    $script:results += [pscustomobject]@{
        ID = $Id
        Name = $Name
        Status = $Status
        Detail = $Detail
    }
}

function Get-PromMetricValue {
    param([string]$MetricName)
    try {
        $resp = Invoke-RestMethod -Uri "$promUrl/api/v1/query?query=sum($MetricName)" -TimeoutSec 5
        if ($resp.status -eq "success") {
            if ($resp.data.result.Count -gt 0) { return [double]$resp.data.result[0].value[1] }
            return 0.0
        }
        return $null
    } catch {
        return -1.0
    }
}

function Wait-OrderStatus {
    param(
        [string]$OrderId,
        [string]$Jwt,
        [string]$ExpectedStatus,
        [int]$Attempts = 15,
        [int]$DelaySeconds = 2
    )
    $last = $null
    for ($i = 0; $i -lt $Attempts; $i++) {
        Start-Sleep -Seconds $DelaySeconds
        try {
            $last = Invoke-RestMethod -Uri "$backendUrl/v1/orders/$OrderId" `
                -Headers @{ "Authorization" = "Bearer $Jwt" } -TimeoutSec 10
            if ($last.status -eq $ExpectedStatus) { return $last }
        } catch {
            $last = $null
        }
    }
    return $last
}

function Wait-MetricIncrease {
    param(
        [string]$MetricName,
        [double]$Before,
        [int]$Attempts = 15,
        [int]$DelaySeconds = 2
    )
    if ($null -eq $Before -or $Before -lt 0) { return -1.0 }
    $after = $Before
    for ($i = 0; $i -lt $Attempts; $i++) {
        Start-Sleep -Seconds $DelaySeconds
        $current = Get-PromMetricValue $MetricName
        if ($null -ne $current -and $current -ge 0) { $after = $current }
        if ($after -gt $Before) { return $after }
    }
    return $after
}

$expEmail = "exp-" + [guid]::NewGuid().ToString().Substring(0,8) + "@payonce.local"
$regBody = @{
    email = $expEmail
    password = "ExpPassword123!"
    fullName = "Exp User"
    merchantName = "Exp Merchant"
} | ConvertTo-Json
$jwt = $null
$setupError = $null
try {
    $auth = Invoke-RestMethod -Uri "$backendUrl/v1/auth/register" -Method Post `
        -ContentType "application/json" -Body $regBody -TimeoutSec 15
    $jwt = $auth.accessToken
} catch {
    $setupError = $_.Exception.Message
}

function New-DemoOrderAndPay {
    param([string]$SimulateMode, [int]$AmountPaise = 10000)
    $idem = [guid]::NewGuid().ToString()
    $orderBody = @{
        stallId = "stall-exp"
        amountPaise = $AmountPaise
        currency = "INR"
    } | ConvertTo-Json
    $order = Invoke-RestMethod -Uri "$backendUrl/v1/orders" -Method Post -ContentType "application/json" `
        -Headers @{ "Authorization" = "Bearer $jwt"; "Idempotency-Key" = $idem } -Body $orderBody -TimeoutSec 15
    $attIdem = [guid]::NewGuid().ToString()
    $payBody = @{
        simulateMode = $SimulateMode
    } | ConvertTo-Json
    $pay = Invoke-RestMethod -Uri "$backendUrl/v1/orders/$($order.orderId)/attempts" -Method Post -ContentType "application/json" `
        -Headers @{ "Authorization" = "Bearer $jwt"; "Idempotency-Key" = $attIdem; "X-Correlation-ID" = "exp-$SimulateMode-$idem" } `
        -Body $payBody -TimeoutSec 15
    return @{ order = $order; pay = $pay; corrId = "exp-$SimulateMode-$idem" }
}

if (-not $jwt) {
    foreach ($id in $expectedIds) {
        $name = if ($id -eq "TRACE") { "Tempo trace retrieval" } else { $id }
        Set-ExperimentResult -Id $id -Name $name -Status "FAIL" -Detail "Setup failed: registration error: $setupError"
    }
} else {
    # EXP-01: Normal successful payment
    try {
        $before01 = Get-PromMetricValue "payonce_payments_outcomes_total"
        $r01 = New-DemoOrderAndPay -SimulateMode "SUCCESS"
        $ord01 = Wait-OrderStatus -OrderId $r01.order.orderId -Jwt $jwt -ExpectedStatus "PAID" -Attempts 10
        $after01 = Wait-MetricIncrease -MetricName "payonce_payments_outcomes_total" -Before $before01 -Attempts 10
        $ok01 = ($null -ne $ord01 -and $ord01.status -eq "PAID" -and $before01 -ge 0 -and $after01 -gt $before01)
        Set-ExperimentResult -Id "EXP-01" -Name "Normal successful payment" `
            -Status $(if ($ok01) { "PASS" } else { "FAIL" }) `
            -Detail "orderId=$($r01.order.orderId) status=$($ord01.status) metric=$before01->$after01"
    } catch {
        Set-ExperimentResult -Id "EXP-01" -Name "Normal successful payment" -Status "FAIL" -Detail $_.Exception.Message
    }

    # EXP-02: DROP response loss recovery (must reach PAID and increment committed outcome counter once)
    try {
        $before02 = Get-PromMetricValue "payonce_payments_outcomes_total"
        $r02 = New-DemoOrderAndPay -SimulateMode "DROP"
        $ord02 = Wait-OrderStatus -OrderId $r02.order.orderId -Jwt $jwt -ExpectedStatus "PAID" -Attempts 15
        $after02 = Wait-MetricIncrease -MetricName "payonce_payments_outcomes_total" -Before $before02 -Attempts 15
        $ok02 = ($null -ne $ord02 -and $ord02.status -eq "PAID" -and $before02 -ge 0 -and $after02 -gt $before02)
        Set-ExperimentResult -Id "EXP-02" -Name "DROP response loss recovery" `
            -Status $(if ($ok02) { "PASS" } else { "FAIL" }) `
            -Detail "orderId=$($r02.order.orderId) status=$($ord02.status) metric=$before02->$after02"
    } catch {
        Set-ExperimentResult -Id "EXP-02" -Name "DROP response loss recovery" -Status "FAIL" -Detail $_.Exception.Message
    }

    # EXP-03: SETTLE_SUCCESS
    try {
        $r03 = New-DemoOrderAndPay -SimulateMode "SETTLE_SUCCESS"
        $ord03 = Wait-OrderStatus -OrderId $r03.order.orderId -Jwt $jwt -ExpectedStatus "PAID" -Attempts 15
        $ok03 = ($null -ne $ord03 -and $ord03.status -eq "PAID")
        Set-ExperimentResult -Id "EXP-03" -Name "SETTLE_SUCCESS" `
            -Status $(if ($ok03) { "PASS" } else { "FAIL" }) `
            -Detail "orderId=$($r03.order.orderId) status=$($ord03.status)"
    } catch {
        Set-ExperimentResult -Id "EXP-03" -Name "SETTLE_SUCCESS" -Status "FAIL" -Detail $_.Exception.Message
    }

    # EXP-04: SETTLE_FAILURE
    try {
        $r04 = New-DemoOrderAndPay -SimulateMode "SETTLE_FAILURE"
        $ord04 = Wait-OrderStatus -OrderId $r04.order.orderId -Jwt $jwt -ExpectedStatus "FAILED" -Attempts 15
        $ok04 = ($null -ne $ord04 -and $ord04.status -eq "FAILED")
        Set-ExperimentResult -Id "EXP-04" -Name "SETTLE_FAILURE" `
            -Status $(if ($ok04) { "PASS" } else { "FAIL" }) `
            -Detail "orderId=$($r04.order.orderId) status=$($ord04.status)"
    } catch {
        Set-ExperimentResult -Id "EXP-04" -Name "SETTLE_FAILURE" -Status "FAIL" -Detail $_.Exception.Message
    }

    # EXP-07: Rate limiting (hit /v1/auth/login with invalid creds >5 times)
    try {
        $before07 = Get-PromMetricValue "payonce_security_rate_limit_rejected_total"
        $got429 = $false
        for ($i = 0; $i -lt 10; $i++) {
            try {
                Invoke-RestMethod -Uri "$backendUrl/v1/auth/login" -Method Post -ContentType "application/json" `
                    -Body '{"email":"ratelimit-exp@payonce.local","password":"wrong-password"}' -TimeoutSec 10 | Out-Null
            } catch {
                if ($_.Exception.Response -and $_.Exception.Response.StatusCode.value__ -eq 429) {
                    $got429 = $true
                    break
                }
            }
        }
        $after07 = Wait-MetricIncrease -MetricName "payonce_security_rate_limit_rejected_total" -Before $before07 -Attempts 10
        $ok07 = ($got429 -and $before07 -ge 0 -and $after07 -gt $before07)
        Set-ExperimentResult -Id "EXP-07" -Name "Rate limiting" `
            -Status $(if ($ok07) { "PASS" } else { "FAIL" }) `
            -Detail "got429=$got429 metric=$before07->$after07"
    } catch {
        Set-ExperimentResult -Id "EXP-07" -Name "Rate limiting" -Status "FAIL" -Detail $_.Exception.Message
    }

    # EXP-09: Alert rules loaded in Prometheus
    try {
        $alerts = Invoke-RestMethod -Uri "$promUrl/api/v1/rules" -TimeoutSec 10
        $ruleCount = ($alerts.data.groups | ForEach-Object { $_.rules.Count } | Measure-Object -Sum).Sum
        $ok09 = ($null -ne $ruleCount -and $ruleCount -ge 5)
        Set-ExperimentResult -Id "EXP-09" -Name "Alert rules active in Prometheus" `
            -Status $(if ($ok09) { "PASS" } else { "FAIL" }) `
            -Detail "ruleCount=$ruleCount expected>=5"
    } catch {
        Set-ExperimentResult -Id "EXP-09" -Name "Alert rules active in Prometheus" -Status "FAIL" -Detail $_.Exception.Message
    }

    # TRACE: Tempo trace retrieval (poll for traces emitted by the experiments above)
    try {
        $traceCount = 0
        $firstTraceId = "none"
        for ($i = 0; $i -lt 15; $i++) {
            Start-Sleep -Seconds 2
            try {
                $tempoSearch = Invoke-RestMethod -Uri "$tempoUrl/api/search?limit=5" -TimeoutSec 10
                $traceCount = if ($tempoSearch.traces) { @($tempoSearch.traces).Count } else { 0 }
                $firstTraceId = if ($traceCount -gt 0) { $tempoSearch.traces[0].traceID } else { "none" }
                if ($traceCount -gt 0) { break }
            } catch {
                $traceCount = 0
            }
        }
        $okTrace = ($traceCount -gt 0)
        Set-ExperimentResult -Id "TRACE" -Name "Tempo trace retrieval" `
            -Status $(if ($okTrace) { "PASS" } else { "FAIL" }) `
            -Detail "tracesFound=$traceCount latestTraceId=$firstTraceId"
    } catch {
        Set-ExperimentResult -Id "TRACE" -Name "Tempo trace retrieval" -Status "FAIL" -Detail $_.Exception.Message
    }
}

foreach ($id in $expectedIds) {
    if (-not ($results | Where-Object { $_.ID -eq $id })) {
        Set-ExperimentResult -Id $id -Name $id -Status "FAIL" -Detail "NOT TESTED: mandatory live experiment result missing"
    }
}

$ordered = @()
foreach ($id in $expectedIds) {
    $ordered += @($results | Where-Object { $_.ID -eq $id } | Select-Object -First 1)
}

$ordered | Format-Table -AutoSize
$passCount = @($ordered | Where-Object { $_.Status -eq "PASS" }).Count
$failCount = @($ordered | Where-Object { $_.Status -ne "PASS" }).Count
Write-Host "LIVE_EXPERIMENTS_SUMMARY total=$($expectedIds.Count) pass=$passCount fail=$failCount"

if ($ResultsJsonPath) {
    $ordered | ConvertTo-Json -Depth 4 | Set-Content -Path $ResultsJsonPath -Encoding UTF8
}

if ($failCount -gt 0) { exit 1 }
exit 0
