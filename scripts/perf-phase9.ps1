param(
    [string]$BackendUrl = "http://localhost:8080",
    [string]$FrontendUrl = "http://localhost:5173",
    [int]$Orders = 12,
    [int]$WarmupOrders = 2,
    [string]$OutputFile = ""
)

$ErrorActionPreference = "Stop"
$repoRoot = Split-Path -Parent $PSScriptRoot
if (-not $OutputFile) { $OutputFile = Join-Path $repoRoot "results\phase9-performance.json" }

function Get-Percentile {
    param([double[]]$Values, [double]$Percentile)
    if (-not $Values -or $Values.Count -eq 0) { return $null }
    $sorted = @($Values | Sort-Object)
    $rank = [math]::Ceiling(($Percentile / 100.0) * $sorted.Count) - 1
    if ($rank -lt 0) { $rank = 0 }
    if ($rank -ge $sorted.Count) { $rank = $sorted.Count - 1 }
    return [math]::Round([double]$sorted[$rank], 2)
}

function Get-Stats {
    param([double[]]$Values)
    if (-not $Values -or $Values.Count -eq 0) {
        return [pscustomobject]@{ count = 0; minMs = $null; p50Ms = $null; p95Ms = $null; maxMs = $null; meanMs = $null }
    }
    $sorted = @($Values | Sort-Object)
    $mean = ($Values | Measure-Object -Average).Average
    return [pscustomobject]@{
        count = $Values.Count
        minMs = [math]::Round([double]$sorted[0], 2)
        p50Ms = Get-Percentile -Values $Values -Percentile 50
        p95Ms = Get-Percentile -Values $Values -Percentile 95
        maxMs = [math]::Round([double]$sorted[$sorted.Count - 1], 2)
        meanMs = [math]::Round([double]$mean, 2)
    }
}

function Invoke-OrderCreate {
    param([string]$StallId, [int]$AmountPaise, [string]$IdempotencyKey)
    $body = @{ stallId = $StallId; amountPaise = $AmountPaise } | ConvertTo-Json
    return Invoke-RestMethod -Uri "$BackendUrl/v1/orders" -Method Post -ContentType "application/json" `
        -Headers @{ "Authorization" = "Bearer $jwt"; "Idempotency-Key" = $IdempotencyKey } -Body $body -TimeoutSec 60
}

function Invoke-Attempt {
    param([string]$OrderId, [string]$IdempotencyKey, [string]$CheckoutToken)
    $body = @{ simulateMode = "SUCCESS" } | ConvertTo-Json
    return Invoke-RestMethod -Uri "$BackendUrl/v1/orders/$OrderId/attempts" -Method Post -ContentType "application/json" `
        -Headers @{
            "Authorization" = "Bearer $jwt"
            "Idempotency-Key" = $IdempotencyKey
            "X-Checkout-Token" = $CheckoutToken
            "X-Correlation-ID" = "p9-perf-$runId"
        } -Body $body -TimeoutSec 60
}

function Wait-OrderPaid {
    param([string]$OrderId, [string]$CheckoutToken)
    $sw = [System.Diagnostics.Stopwatch]::StartNew()
    for ($i = 0; $i -lt 90; $i++) {
        Start-Sleep -Seconds 1
        try {
            $o = Invoke-RestMethod -Uri "$BackendUrl/v1/orders/$OrderId" -TimeoutSec 60 `
                -Headers @{ "Authorization" = "Bearer $jwt"; "X-Checkout-Token" = $CheckoutToken }
            if ($o.status -eq "PAID") {
                $sw.Stop()
                return [pscustomobject]@{ Paid = $true; Ms = $sw.Elapsed.TotalMilliseconds; Status = $o.status }
            }
        } catch {}
    }
    $sw.Stop()
    return [pscustomobject]@{ Paid = $false; Ms = $sw.Elapsed.TotalMilliseconds; Status = "timeout" }
}

$runId = [guid]::NewGuid().ToString("N").Substring(0, 12)
$registration = $null
for ($regTry = 0; $regTry -lt 5; $regTry++) {
    try {
        $regBody = @{
            email = "p9perf-$runId@payonce.local"
            password = "PerfPassword123!"
            fullName = "Phase 9 Perf"
            merchantName = "Phase 9 Perf $runId"
        } | ConvertTo-Json
        $registration = Invoke-RestMethod -Uri "$BackendUrl/v1/auth/register" -Method Post -ContentType "application/json" `
            -Body $regBody -TimeoutSec 60
        break
    } catch {
        $status = $null
        if ($_.Exception.Response) { $status = $_.Exception.Response.StatusCode.value__ }
        if ($regTry -lt 4 -and $status -eq 429) {
            Write-Host "Registration rate limit reached; waiting 61s before retrying registration."
            Start-Sleep -Seconds 61
            continue
        }
        if ($regTry -lt 4 -and ($status -eq 503 -or $status -eq 502)) {
            Write-Host "Registration temporarily unavailable (HTTP $status); retrying after backend/Redis warm-up."
            Start-Sleep -Seconds 10
            continue
        }
        throw
    }
}
if (-not $registration -or -not $registration.accessToken) { throw "Perf setup failed: no access token" }
$jwt = [string]$registration.accessToken
$amountPaise = 10000
$createMs = @()
$attemptMs = @()
$completionMs = @()
$errors = @()
$paid = 0

for ($w = 0; $w -lt $WarmupOrders; $w++) {
    try {
        $o = Invoke-OrderCreate -StallId "stall-p9perf-$runId-warm-$w" -AmountPaise $amountPaise -IdempotencyKey ([guid]::NewGuid().ToString())
        $null = Invoke-Attempt -OrderId $o.orderId -IdempotencyKey ([guid]::NewGuid().ToString()) -CheckoutToken ([string]$o.checkoutToken)
        Start-Sleep -Milliseconds 800
    } catch {
        Write-Host "Warmup $w failed: $($_.Exception.Message)"
    }
}

$totalSw = [System.Diagnostics.Stopwatch]::StartNew()
for ($i = 0; $i -lt $Orders; $i++) {
    try {
        $swCreate = [System.Diagnostics.Stopwatch]::StartNew()
        $order = Invoke-OrderCreate -StallId "stall-p9perf-$runId-$i" -AmountPaise $amountPaise -IdempotencyKey ([guid]::NewGuid().ToString())
        $swCreate.Stop()
        $createMs += $swCreate.Elapsed.TotalMilliseconds

        $token = [string]$order.checkoutToken
        $swAttempt = [System.Diagnostics.Stopwatch]::StartNew()
        $attempt = Invoke-Attempt -OrderId $order.orderId -IdempotencyKey ([guid]::NewGuid().ToString()) -CheckoutToken $token
        $swAttempt.Stop()
        $attemptMs += $swAttempt.Elapsed.TotalMilliseconds

        $wait = Wait-OrderPaid -OrderId $order.orderId -CheckoutToken $token
        $completionMs += $wait.Ms
        if ($wait.Paid) { $paid++ }
        else { $errors += "order[$i] $($order.orderId) attempt=$($attempt.attemptId) status=$($wait.Status)" }
    } catch {
        $errors += "order[$i] exception: $($_.Exception.Message)"
    }
}
$totalSw.Stop()

$proxySamples = @()
$homepageSamples = @()
for ($i = 0; $i -lt 20; $i++) {
    try {
        $sw = [System.Diagnostics.Stopwatch]::StartNew()
        $resp = Invoke-WebRequest -Uri "$FrontendUrl/v1/health" -TimeoutSec 20 -UseBasicParsing
        $sw.Stop()
        if ($resp.StatusCode -eq 200) { $proxySamples += $sw.Elapsed.TotalMilliseconds }
    } catch {}
}
for ($i = 0; $i -lt 10; $i++) {
    try {
        $sw = [System.Diagnostics.Stopwatch]::StartNew()
        $resp = Invoke-WebRequest -Uri "$FrontendUrl/" -TimeoutSec 20 -UseBasicParsing
        $sw.Stop()
        if ($resp.StatusCode -eq 200) { $homepageSamples += $sw.Elapsed.TotalMilliseconds }
    } catch {}
}

$success = ($paid -eq $Orders -and $errors.Count -eq 0)
$totalSeconds = [math]::Round($totalSw.Elapsed.TotalSeconds, 3)
$throughput = if ($totalSeconds -gt 0) { [math]::Round($Orders / ($totalSeconds / 60.0), 2) } else { $null }
$branch = ""
$commit = ""
try { $branch = (& git -C $repoRoot rev-parse --abbrev-ref HEAD).Trim() } catch {}
try { $commit = (& git -C $repoRoot rev-parse --short HEAD).Trim() } catch {}

$output = [pscustomobject]@{
    generatedAt = (Get-Date).ToString("o")
    branch = $branch
    commit = $commit
    runId = $runId
    configuration = [pscustomobject]@{
        orders = $Orders
        warmupOrders = $WarmupOrders
        amountPaise = $amountPaise
        simulateMode = "SUCCESS"
        concurrency = 1
        backendUrl = $BackendUrl
        frontendUrl = $FrontendUrl
        note = "Sequential local Docker Desktop benchmark bounded below the configured 20/min/IP checkout rate limit; not a production load or capacity benchmark."
    }
    result = [pscustomobject]@{
        success = $success
        paidOrders = $paid
        failedOrders = ($Orders - $paid)
        errorRate = if ($Orders -gt 0) { [math]::Round((($Orders - $paid) / [double]$Orders), 4) } else { $null }
        totalSeconds = $totalSeconds
        throughputOrdersPerMin = $throughput
        errors = $errors
    }
    latencyMs = [pscustomobject]@{
        orderCreate = Get-Stats -Values $createMs
        attemptSubmit = Get-Stats -Values $attemptMs
        paymentCompletion = Get-Stats -Values $completionMs
        frontendProxyHealth = Get-Stats -Values $proxySamples
        frontendHomepage = Get-Stats -Values $homepageSamples
    }
}
$outDir = Split-Path -Parent $OutputFile
if ($outDir -and -not (Test-Path $outDir)) { New-Item -ItemType Directory -Path $outDir -Force | Out-Null }
$utf8NoBom = New-Object System.Text.UTF8Encoding($false)
[System.IO.File]::WriteAllText($OutputFile, ($output | ConvertTo-Json -Depth 8), $utf8NoBom)

Write-Host "=== Phase 9 Bounded Performance Verification ==="
Write-Host "Orders=$Orders paid=$paid failed=$($Orders - $paid) totalSeconds=$totalSeconds throughputOrdersPerMin=$throughput"
Write-Host "orderCreate p50=$($output.latencyMs.orderCreate.p50Ms)ms p95=$($output.latencyMs.orderCreate.p95Ms)ms"
Write-Host "attemptSubmit p50=$($output.latencyMs.attemptSubmit.p50Ms)ms p95=$($output.latencyMs.attemptSubmit.p95Ms)ms"
Write-Host "paymentCompletion p50=$($output.latencyMs.paymentCompletion.p50Ms)ms p95=$($output.latencyMs.paymentCompletion.p95Ms)ms"
Write-Host "frontendProxyHealth p50=$($output.latencyMs.frontendProxyHealth.p50Ms)ms p95=$($output.latencyMs.frontendProxyHealth.p95Ms)ms"
if ($errors.Count -gt 0) { $errors | ForEach-Object { Write-Host "ERROR: $_" } }
Write-Host "PERF_PHASE9_RESULT=$(if ($success) { 'PASS' } else { 'FAIL' })"
Write-Host "Performance evidence written to: $OutputFile"
if ($success) { exit 0 }
exit 1

