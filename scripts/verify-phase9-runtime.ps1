param(
    [string]$BackendUrl = "http://localhost:8080",
    [string]$FrontendUrl = "http://localhost:5173",
    [string]$ProcessorUrl = "http://localhost:8090",
    [string]$OutputFile = "",
    [switch]$SkipRestart
)

$ErrorActionPreference = "Stop"
$repoRoot = Split-Path -Parent $PSScriptRoot
if (-not $OutputFile) { $OutputFile = Join-Path $repoRoot "results\phase9-runtime-verification.json" }
$webhookSecret = if ($env:WEBHOOK_SECRET) { $env:WEBHOOK_SECRET } else { "dev_sandbox_webhook_secret_change_me" }
$expectedIds = @(
    "normal-payment",
    "drop-recovery",
    "settle-success",
    "settle-failure",
    "idempotency",
    "duplicate-refund",
    "reconciliation",
    "restart-persistence"
)
$script:checks = @()
$script:jwt = $null
$script:normal = $null
$script:drop = $null
$script:settleSuccess = $null
$script:settleFailure = $null
$script:idem = $null
$script:duplicate = $null
$script:findingsBefore = ""

function Add-RuntimeCheck {
    param([string]$Id, [string]$Status, [string]$Detail)
    $script:checks = @($script:checks | Where-Object { $_.id -ne $Id })
    $script:checks += [pscustomobject]@{
        id = $Id
        status = $Status
        detail = $Detail
    }
}

function Invoke-RuntimeScenario {
    param([string]$Id, [scriptblock]$Body)
    try {
        $detail = & $Body
        Add-RuntimeCheck -Id $Id -Status "PASS" -Detail ([string]$detail)
    } catch {
        Add-RuntimeCheck -Id $Id -Status "FAIL" -Detail $_.Exception.Message
    }
}

function Psql {
    param([string]$Sql)
    $out = & docker exec payonce-postgres psql -U payonce -d payonce -v ON_ERROR_STOP=1 -t -A -c $Sql 2>&1
    if ($LASTEXITCODE -ne 0) { throw "psql failed: $($out -join ' ')" }
    return (($out | Out-String).Trim())
}

function Get-FindingsCounts {
    return (Psql "SELECT COALESCE(string_agg(status || '=' || cnt, ', ' ORDER BY status), '') FROM (SELECT status, COUNT(*)::text AS cnt FROM financial_reconciliation_findings GROUP BY status) s")
}

function Wait-For {
    # Named ProbeAction (not Probe) so nested scriptblocks in Wait-HTTP can keep
    # referring to Wait-HTTP's $Probe parameter instead of recursing into themselves.
    param([scriptblock]$ProbeAction, [string]$Label, [int]$Attempts = 120, [int]$DelaySeconds = 2)
    $last = $null
    for ($i = 0; $i -lt $Attempts; $i++) {
        try {
            $last = & $ProbeAction
            if ($last.Ok) { return $last }
        } catch {
            $last = [pscustomobject]@{ Ok = $false; Error = $_.Exception.Message }
        }
        Start-Sleep -Seconds $DelaySeconds
    }
    throw "Timed out waiting for $Label; last=$($last | ConvertTo-Json -Compress -Depth 4)"
}

function Invoke-Webhook {
    param([string]$Body)
    $ts = [string][DateTimeOffset]::UtcNow.ToUnixTimeSeconds()
    $keyBytes = [Text.Encoding]::UTF8.GetBytes($webhookSecret)
    $hmac = New-Object System.Security.Cryptography.HMACSHA256(, $keyBytes)
    $sigBytes = $hmac.ComputeHash([Text.Encoding]::UTF8.GetBytes("$ts.$Body"))
    $sig = ([BitConverter]::ToString($sigBytes) -replace "-", "").ToLowerInvariant()
    return Invoke-RestMethod -Uri "$BackendUrl/v1/webhooks/processor" -Method Post -ContentType "application/json" `
        -Headers @{ "X-Webhook-Signature" = $sig; "X-Webhook-Timestamp" = $ts } -Body $Body -TimeoutSec 60
}

function Invoke-OrderCreate {
    param([string]$BaseUrl, [string]$StallId, [int]$AmountPaise, [string]$IdempotencyKey)
    $headers = @{ "Idempotency-Key" = $IdempotencyKey }
    if ($script:jwt) { $headers["Authorization"] = "Bearer $($script:jwt)" }
    $body = @{ stallId = $StallId; amountPaise = $AmountPaise } | ConvertTo-Json
    return Invoke-RestMethod -Uri "$BaseUrl/v1/orders" -Method Post -ContentType "application/json" `
        -Headers $headers -Body $body -TimeoutSec 60
}

function Invoke-Attempt {
    param([string]$BaseUrl, [string]$OrderId, [string]$IdempotencyKey, [string]$SimulateMode, [string]$CheckoutToken)
    $headers = @{
        "Idempotency-Key" = $IdempotencyKey
        "X-Correlation-ID" = "p9-runtime-$runId"
    }
    if ($CheckoutToken) { $headers["X-Checkout-Token"] = $CheckoutToken }
    if ($script:jwt) { $headers["Authorization"] = "Bearer $($script:jwt)" }
    $body = @{ simulateMode = $SimulateMode } | ConvertTo-Json
    return Invoke-RestMethod -Uri "$BaseUrl/v1/orders/$OrderId/attempts" -Method Post -ContentType "application/json" `
        -Headers $headers -Body $body -TimeoutSec 60
}

function Get-OrderApi {
    param([string]$BaseUrl, [string]$OrderId, [string]$CheckoutToken = "")
    $h = @{ "Authorization" = "Bearer $($script:jwt)" }
    if ($CheckoutToken) { $h["X-Checkout-Token"] = $CheckoutToken }
    return Invoke-RestMethod -Uri "$BaseUrl/v1/orders/$OrderId" -Headers $h -TimeoutSec 60
}

function Wait-OrderStatus {
    param([string]$OrderId, [string]$Expected, [string]$CheckoutToken = "", [int]$Attempts = 120, [int]$DelaySeconds = 2)
    for ($i = 0; $i -lt $Attempts; $i++) {
        Start-Sleep -Seconds $DelaySeconds
        try {
            $o = Get-OrderApi -BaseUrl $BackendUrl -OrderId $OrderId -CheckoutToken $CheckoutToken
            if ($o.status -eq $Expected) { return $o }
        } catch {}
    }
    $last = "unknown"
    try { $last = (Get-OrderApi -BaseUrl $BackendUrl -OrderId $OrderId -CheckoutToken $CheckoutToken).status } catch {}
    throw "Order $OrderId did not reach $Expected (last=$last)"
}

function Get-Summary {
    param([string]$OrderId)
    $row = Psql "SELECT COALESCE(classification,'') || '|' || COALESCE(gross_collected_paise::text,'0') || '|' || COALESCE(refunded_paise::text,'0') || '|' || COALESCE(net_collected_paise::text,'0') FROM order_financial_summaries WHERE order_id = '$OrderId'"
    $parts = $row -split '\|'
    if ($parts.Count -lt 4) {
        return [pscustomobject]@{ Classification = ""; Gross = ""; Refunded = ""; Net = "" }
    }
    return [pscustomobject]@{
        Classification = $parts[0]
        Gross = $parts[1]
        Refunded = $parts[2]
        Net = $parts[3]
    }
}

function Wait-Summary {
    param([string]$OrderId, [string]$ExpectedClassification, [string]$ExpectedGross, [string]$ExpectedRefunded, [string]$ExpectedNet, [int]$Attempts = 120, [int]$DelaySeconds = 2)
    return Wait-For -Label "summary $OrderId" -Attempts $Attempts -DelaySeconds $DelaySeconds -ProbeAction {
        $s = Get-Summary -OrderId $OrderId
        $ok = ($s.Classification -eq $ExpectedClassification)
        if ($ExpectedGross -ne "") { $ok = $ok -and ($s.Gross -eq $ExpectedGross) }
        if ($ExpectedRefunded -ne "") { $ok = $ok -and ($s.Refunded -eq $ExpectedRefunded) }
        if ($ExpectedNet -ne "") { $ok = $ok -and ($s.Net -eq $ExpectedNet) }
        [pscustomobject]@{ Ok = $ok; Summary = $s }
    }
}

function Wait-HTTP {
    param([scriptblock]$Probe, [string]$Label, [int]$Attempts = 120, [int]$DelaySeconds = 2)
    return Wait-For -Label $Label -Attempts $Attempts -DelaySeconds $DelaySeconds -ProbeAction {
        try {
            $res = & $Probe
            if ($res.Ok) { return $res }
            return [pscustomobject]@{ Ok = $false }
        } catch {
            return [pscustomobject]@{ Ok = $false; Error = $_.Exception.Message }
        }
    }
}

$runId = [guid]::NewGuid().ToString("N").Substring(0, 12)
$script:runId = $runId
$setupError = $null
try {
    $script:findingsBefore = Get-FindingsCounts
    $email = "p9r-$runId@payonce.local"
    $regBody = @{
        email = $email
        password = "RuntimePassword123!"
        fullName = "Phase 9 Runtime"
        merchantName = "Phase 9 Runtime $runId"
    } | ConvertTo-Json
    $auth = $null
    for ($regTry = 0; $regTry -lt 5; $regTry++) {
        try {
            $auth = Invoke-RestMethod -Uri "$BackendUrl/v1/auth/register" -Method Post -ContentType "application/json" `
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
    if (-not $auth -or -not $auth.accessToken) { throw "Registration returned no access token" }
    $script:jwt = [string]$auth.accessToken
} catch {
    $setupError = $_.Exception.Message
}

Invoke-RuntimeScenario -Id "normal-payment" -Body {
    if ($setupError) { throw "setup failed: $setupError" }
    $amount = 10000
    $order = Invoke-OrderCreate -BaseUrl $FrontendUrl -StallId "stall-p9rt-$runId-normal" -AmountPaise $amount -IdempotencyKey ([guid]::NewGuid().ToString())
    $tok = [string]$order.checkoutToken
    $pay = Invoke-Attempt -BaseUrl $FrontendUrl -OrderId $order.orderId -IdempotencyKey ([guid]::NewGuid().ToString()) -SimulateMode "SUCCESS" -CheckoutToken $tok
    $final = Wait-OrderStatus -OrderId $order.orderId -Expected "PAID" -CheckoutToken $tok
    $sum = Wait-Summary -OrderId $order.orderId -ExpectedClassification "CONSISTENT" -ExpectedGross "$amount" -ExpectedRefunded "0" -ExpectedNet "$amount"
    $findingCount = Psql "SELECT COUNT(*) FROM financial_reconciliation_findings WHERE order_id = '$($order.orderId)'"
    if ($findingCount -ne "0") { throw "Isolated order unexpectedly has $findingCount reconciliation finding(s)" }
    $script:normal = [pscustomobject]@{
        OrderId = [string]$order.orderId
        AttemptId = [string]$pay.attemptId
        CheckoutToken = $tok
        Status = [string]$final.status
        Classification = [string]$sum.Summary.Classification
        AmountPaise = $amount
    }
    return "orderId=$($order.orderId) attemptId=$($pay.attemptId) via=$FrontendUrl status=$($final.status) summary=$($sum.Summary.Classification) gross=$($sum.Summary.Gross) net=$($sum.Summary.Net)"
}

Invoke-RuntimeScenario -Id "drop-recovery" -Body {
    if ($setupError) { throw "setup failed: $setupError" }
    $amount = 11000
    $order = Invoke-OrderCreate -BaseUrl $BackendUrl -StallId "stall-p9rt-$runId-drop" -AmountPaise $amount -IdempotencyKey ([guid]::NewGuid().ToString())
    $tok = [string]$order.checkoutToken
    $pay = Invoke-Attempt -BaseUrl $BackendUrl -OrderId $order.orderId -IdempotencyKey ([guid]::NewGuid().ToString()) -SimulateMode "DROP" -CheckoutToken $tok
    $final = Wait-OrderStatus -OrderId $order.orderId -Expected "PAID" -CheckoutToken $tok -Attempts 180
    $sum = Wait-Summary -OrderId $order.orderId -ExpectedClassification "CONSISTENT" -ExpectedGross "$amount" -ExpectedRefunded "0" -ExpectedNet "$amount"
    $findingCount = Psql "SELECT COUNT(*) FROM financial_reconciliation_findings WHERE order_id = '$($order.orderId)'"
    if ($findingCount -ne "0") { throw "Isolated DROP order unexpectedly has $findingCount reconciliation finding(s)" }
    $script:drop = [pscustomobject]@{
        OrderId = [string]$order.orderId
        AttemptId = [string]$pay.attemptId
        Status = [string]$final.status
        Classification = [string]$sum.Summary.Classification
    }
    return "orderId=$($order.orderId) attemptId=$($pay.attemptId) status=$($final.status) summary=$($sum.Summary.Classification)"
}

Invoke-RuntimeScenario -Id "settle-success" -Body {
    if ($setupError) { throw "setup failed: $setupError" }
    $amount = 12000
    $order = Invoke-OrderCreate -BaseUrl $BackendUrl -StallId "stall-p9rt-$runId-ss" -AmountPaise $amount -IdempotencyKey ([guid]::NewGuid().ToString())
    $tok = [string]$order.checkoutToken
    $pay = Invoke-Attempt -BaseUrl $BackendUrl -OrderId $order.orderId -IdempotencyKey ([guid]::NewGuid().ToString()) -SimulateMode "SETTLE_SUCCESS" -CheckoutToken $tok
    $final = Wait-OrderStatus -OrderId $order.orderId -Expected "PAID" -CheckoutToken $tok -Attempts 180
    $sum = Wait-Summary -OrderId $order.orderId -ExpectedClassification "CONSISTENT" -ExpectedGross "$amount" -ExpectedRefunded "0" -ExpectedNet "$amount"
    $script:settleSuccess = [pscustomobject]@{
        OrderId = [string]$order.orderId
        AttemptId = [string]$pay.attemptId
        Status = [string]$final.status
        Classification = [string]$sum.Summary.Classification
    }
    return "orderId=$($order.orderId) attemptId=$($pay.attemptId) status=$($final.status) summary=$($sum.Summary.Classification)"
}

Invoke-RuntimeScenario -Id "settle-failure" -Body {
    if ($setupError) { throw "setup failed: $setupError" }
    $amount = 13000
    $order = Invoke-OrderCreate -BaseUrl $BackendUrl -StallId "stall-p9rt-$runId-sf" -AmountPaise $amount -IdempotencyKey ([guid]::NewGuid().ToString())
    $tok = [string]$order.checkoutToken
    $pay = Invoke-Attempt -BaseUrl $BackendUrl -OrderId $order.orderId -IdempotencyKey ([guid]::NewGuid().ToString()) -SimulateMode "SETTLE_FAILURE" -CheckoutToken $tok
    $final = Wait-OrderStatus -OrderId $order.orderId -Expected "FAILED" -CheckoutToken $tok -Attempts 180
    $script:settleFailure = [pscustomobject]@{
        OrderId = [string]$order.orderId
        AttemptId = [string]$pay.attemptId
        Status = [string]$final.status
    }
    return "orderId=$($order.orderId) attemptId=$($pay.attemptId) status=$($final.status)"
}

Invoke-RuntimeScenario -Id "idempotency" -Body {
    if ($setupError) { throw "setup failed: $setupError" }
    $stall = "stall-p9rt-$runId-idem"
    $amount = 14000
    $orderKey = "idem-order-$runId"
    $orderIds = @()
    $idemOrderToken = ""
    for ($i = 0; $i -lt 3; $i++) {
        $res = Invoke-OrderCreate -BaseUrl $BackendUrl -StallId $stall -AmountPaise $amount -IdempotencyKey $orderKey
        if (-not $idemOrderToken) { $idemOrderToken = [string]$res.checkoutToken }
        $orderIds += [string]$res.orderId
    }
    $uniqueOrderIds = @($orderIds | Select-Object -Unique)
    if ($uniqueOrderIds.Count -ne 1) { throw "Order replay produced $($uniqueOrderIds.Count) unique orderIds: $($uniqueOrderIds -join ',')" }
    $orderId = $uniqueOrderIds[0]
    $orderRows = Psql "SELECT COUNT(*) FROM orders WHERE stall_id = '$stall' AND idempotency_key = '$orderKey'"
    if ($orderRows -ne "1") { throw "Expected 1 persisted order for key, found $orderRows" }

    $conflictStatus = -1
    try {
        $conflictBody = @{ stallId = $stall; amountPaise = 15000 } | ConvertTo-Json
        Invoke-RestMethod -Uri "$BackendUrl/v1/orders" -Method Post -ContentType "application/json" `
            -Headers @{ "Idempotency-Key" = $orderKey; "Authorization" = "Bearer $($script:jwt)" } `
            -Body $conflictBody -TimeoutSec 60 | Out-Null
        $conflictStatus = 200
    } catch {
        if ($_.Exception.Response) { $conflictStatus = [int]$_.Exception.Response.StatusCode.value__ }
    }
    if ($conflictStatus -ne 422) { throw "Conflicting idempotency replay returned HTTP $conflictStatus, expected 422" }
    $orderRowsAfter = Psql "SELECT COUNT(*) FROM orders WHERE stall_id = '$stall' AND idempotency_key = '$orderKey'"
    if ($orderRowsAfter -ne "1") { throw "Conflicting replay changed persisted order count to $orderRowsAfter" }

    $attemptKey = "idem-attempt-$runId"
    $attempts = @()
    for ($i = 0; $i -lt 3; $i++) {
        $res = Invoke-Attempt -BaseUrl $BackendUrl -OrderId $orderId -IdempotencyKey $attemptKey -SimulateMode "SUCCESS" -CheckoutToken $idemOrderToken
        $attempts += [string]$res.attemptId
    }
    $uniqueAttempts = @($attempts | Select-Object -Unique)
    if ($uniqueAttempts.Count -ne 1) { throw "Attempt replay produced $($uniqueAttempts.Count) unique attemptIds" }
    $attemptId = $uniqueAttempts[0]
    $attemptRows = Psql "SELECT COUNT(*) FROM payment_attempts WHERE order_id = '$orderId'"
    if ($attemptRows -ne "1") { throw "Expected 1 attempt row after idempotent replay, found $attemptRows" }
    $final = Wait-OrderStatus -OrderId $orderId -Expected "PAID" -CheckoutToken $idemOrderToken -Attempts 120
    $sum = Wait-Summary -OrderId $orderId -ExpectedClassification "CONSISTENT" -ExpectedGross "$amount" -ExpectedRefunded "0" -ExpectedNet "$amount"
    $processorPayment = Invoke-RestMethod -Uri "$ProcessorUrl/payments/$attemptId" -TimeoutSec 60
    if (-not $processorPayment) { throw "Processor ledger has no payment for $attemptId" }
    $script:idem = [pscustomobject]@{
        OrderId = $orderId
        AttemptId = $attemptId
        OrderReplays = 3
        AttemptReplays = 3
        ConflictStatus = $conflictStatus
        Status = [string]$final.status
        Classification = [string]$sum.Summary.Classification
    }
    return "orderId=$orderId attemptId=$attemptId replays=3/3 conflictHttp=$conflictStatus persistedOrders=$orderRows persistedAttempts=$attemptRows status=$($final.status) summary=$($sum.Summary.Classification)"
}

Invoke-RuntimeScenario -Id "duplicate-refund" -Body {
    if ($setupError) { throw "setup failed: $setupError" }
    $amount = 12500
    $order = Invoke-OrderCreate -BaseUrl $BackendUrl -StallId "stall-p9rt-$runId-dup" -AmountPaise $amount -IdempotencyKey ([guid]::NewGuid().ToString())
    $orderId = [string]$order.orderId
    $dupOrderToken = [string]$order.checkoutToken
    $pay = Invoke-Attempt -BaseUrl $BackendUrl -OrderId $orderId -IdempotencyKey ([guid]::NewGuid().ToString()) -SimulateMode "SUCCESS" -CheckoutToken $dupOrderToken
    $null = Wait-OrderStatus -OrderId $orderId -Expected "PAID" -CheckoutToken $dupOrderToken
    $acceptedAttemptId = [string]$pay.attemptId

    $dupAttemptId = [guid]::NewGuid().ToString()
    $dupOpId = "op_p9rt_dup_$runId"
    $sql = "INSERT INTO payment_attempts (id, order_id, status, amount_paise, idempotency_key, external_operation_id, simulate_mode) VALUES ('$dupAttemptId', '$orderId', 'INITIATED', $amount, 'idem-p9rt-dup-$runId', '$dupOpId', 'SUCCESS')"
    $null = Psql $sql

    $procBody = @{
        paymentId = $dupAttemptId
        orderId = $orderId
        amountPaise = $amount
        currency = "INR"
        externalOperationId = $dupOpId
        simulateMode = "SUCCESS"
    } | ConvertTo-Json
    $procResp = Invoke-RestMethod -Uri "$ProcessorUrl/payments" -Method Post -ContentType "application/json" -Body $procBody -TimeoutSec 60
    $dupProcessorRef = [string]$procResp.processorRef
    if (-not $dupProcessorRef) { throw "Processor did not return processorRef for duplicate payment" }

    $eventId = "evt_p9rt_$runId"
    $whBody = @{
        eventId = $eventId
        provider = "MOCK"
        paymentId = $dupAttemptId
        operationId = $dupOpId
        processorRef = $dupProcessorRef
        status = "SUCCEEDED"
        amountPaise = $amount
        currency = "INR"
    } | ConvertTo-Json
    $whResp = Invoke-Webhook -Body $whBody
    if ($whResp.status -ne "DUPLICATE_COLLECTION_DETECTED") {
        throw "Webhook for duplicate attempt returned status=$($whResp.status), expected DUPLICATE_COLLECTION_DETECTED"
    }

    $refund = Wait-For -Label "corrective refund SUCCEEDED for order $orderId" -Attempts 120 -DelaySeconds 2 -ProbeAction {
        $row = Psql "SELECT id || '|' || status || '|' || COALESCE(processor_ref,'') FROM refunds WHERE order_id = '$orderId' AND payment_attempt_id = '$dupAttemptId'"
        $parts = $row -split '\|'
        [pscustomobject]@{
            Ok = ($parts.Count -ge 2 -and $parts[1] -eq "SUCCEEDED")
            RefundId = $parts[0]
            Status = $(if ($parts.Count -ge 2) { $parts[1] } else { "" })
            ProcessorRef = $(if ($parts.Count -ge 3) { $parts[2] } else { "" })
        }
    }
    $sum = Wait-Summary -OrderId $orderId -ExpectedClassification "CONSISTENT" -ExpectedGross "$($amount * 2)" -ExpectedRefunded "$amount" -ExpectedNet "$amount" -Attempts 180 -DelaySeconds 2
    $checks = Psql "SELECT COALESCE(string_agg(entity_type || ':' || outcome, ',' ORDER BY entity_type), '') FROM financial_reconciliation_checks WHERE order_id = '$orderId'"
    if ($checks -ne "PAYMENT:CONSISTENT,PAYMENT:CONSISTENT,REFUND:CONSISTENT") {
        throw "Unexpected reconciliation checks for ${orderId}: $checks"
    }
    $findingCount = Psql "SELECT COUNT(*) FROM financial_reconciliation_findings WHERE order_id = '$orderId'"
    if ($findingCount -ne "0") { throw "Isolated refund order unexpectedly has $findingCount reconciliation finding(s)" }
    $script:duplicate = [pscustomobject]@{
        OrderId = $orderId
        AcceptedAttemptId = $acceptedAttemptId
        DuplicateAttemptId = $dupAttemptId
        DuplicateProcessorRef = $dupProcessorRef
        WebhookStatus = [string]$whResp.status
        RefundId = [string]$refund.RefundId
        RefundStatus = [string]$refund.Status
        CheckoutToken = $dupOrderToken
        Classification = [string]$sum.Summary.Classification
        Gross = [string]$sum.Summary.Gross
        Refunded = [string]$sum.Summary.Refunded
        Net = [string]$sum.Summary.Net
        Checks = $checks
    }
    return "orderId=$orderId dupAttemptId=$dupAttemptId webhook=$($whResp.status) refundId=$($refund.RefundId) refundStatus=$($refund.Status) summary=$($sum.Summary.Classification) gross=$($sum.Summary.Gross) refunded=$($sum.Summary.Refunded) net=$($sum.Summary.Net) checks=$checks"
}

Invoke-RuntimeScenario -Id "reconciliation" -Body {
    if ($setupError) { throw "setup failed: $setupError" }
    if (-not $script:normal -or -not $script:drop -or -not $script:settleSuccess -or -not $script:duplicate -or -not $script:idem) {
        throw "Prerequisite payment scenarios did not all complete"
    }
    $orderIds = @($script:normal.OrderId, $script:drop.OrderId, $script:settleSuccess.OrderId, $script:idem.OrderId, $script:duplicate.OrderId)
    $consistent = 0
    foreach ($oid in $orderIds) {
        $s = Get-Summary -OrderId $oid
        if ($s.Classification -eq "CONSISTENT") { $consistent++ }
        else { throw "Order $oid summary classification is '$($s.Classification)'" }
    }
    $summaryResp = Invoke-RestMethod -Uri "$BackendUrl/v1/merchant/accounting/summaries" -Headers @{ "Authorization" = "Bearer $($script:jwt)" } -TimeoutSec 60
    $returnedIds = @($summaryResp | ForEach-Object { [string]$_.orderId })
    $missing = @($orderIds | Where-Object { $returnedIds -notcontains $_ })
    if ($missing.Count -gt 0) { throw "Merchant accounting summaries endpoint missing orderIds: $($missing -join ',')" }
    $findingsAfter = Get-FindingsCounts
    return "ordersConsistent=$consistent/$($orderIds.Count) merchantSummariesReturned=$($returnedIds.Count) missing=$($missing.Count) findingsBefore=[$($script:findingsBefore)] findingsAfter=[$findingsAfter] (isolated orders created 0 findings; harness made read-only observations only)"
}

Invoke-RuntimeScenario -Id "restart-persistence" -Body {
    if ($setupError) { throw "setup failed: $setupError" }
    if (-not $script:normal -or -not $script:duplicate) { throw "Prerequisite normal/refund scenarios did not complete" }
    if ($SkipRestart) {
        return "Skipped restart by -SkipRestart; normalOrder=$($script:normal.OrderId) duplicateOrder=$($script:duplicate.OrderId)"
    }
    Push-Location $repoRoot
    try {
        $services = @("postgres", "redis", "mock-processor", "backend", "frontend")
        # docker compose writes restart progress to stderr; with the script-wide
        # ErrorActionPreference=Stop that would surface as a NativeCommandError.
        $previousErrorAction = $ErrorActionPreference
        $ErrorActionPreference = "Continue"
        try {
            $out = (& docker compose restart @services 2>&1 | Out-String)
            $restartExit = $LASTEXITCODE
        } finally {
            $ErrorActionPreference = $previousErrorAction
        }
        if ($restartExit -ne 0) { throw "docker compose restart failed (exit=$restartExit): $($out.Trim())" }
    } finally {
        Pop-Location
    }

    $null = Wait-For -Label "postgres ready after restart" -Attempts 120 -DelaySeconds 2 -ProbeAction {
        $o = & docker exec payonce-postgres pg_isready -U payonce -d payonce 2>&1
        [pscustomobject]@{ Ok = ($LASTEXITCODE -eq 0 -and ($o -join " ") -match "accepting connections") }
    }
    $null = Wait-For -Label "redis ready after restart" -Attempts 120 -DelaySeconds 2 -ProbeAction {
        $o = & docker exec payonce-redis redis-cli ping 2>&1
        [pscustomobject]@{ Ok = ($LASTEXITCODE -eq 0 -and ($o -join " ") -match "PONG") }
    }
    $null = Wait-HTTP -Label "mock-processor health after restart" -Attempts 120 -DelaySeconds 2 -Probe {
        $h = Invoke-RestMethod -Uri "$ProcessorUrl/health" -TimeoutSec 15
        [pscustomobject]@{ Ok = ($h.status -eq "UP") }
    }
    $null = Wait-HTTP -Label "backend health after restart" -Attempts 300 -DelaySeconds 3 -Probe {
        $h = Invoke-RestMethod -Uri "$BackendUrl/v1/health" -TimeoutSec 15
        [pscustomobject]@{ Ok = ($h.status -eq "UP") }
    }
    $null = Wait-HTTP -Label "frontend proxy health after restart" -Attempts 180 -DelaySeconds 3 -Probe {
        $h = Invoke-RestMethod -Uri "$FrontendUrl/v1/health" -TimeoutSec 15
        [pscustomobject]@{ Ok = ($h.status -eq "UP") }
    }

    # A backend cold start can take several minutes; the 15-minute access token and
    # checkout token issued before the restart may expire while waiting. Re-authenticate
    # the isolated run merchant so the read-only persistence assertions use the
    # merchant ownership path. This creates no orders, attempts or payments.
    $loginBody = @{ email = "p9r-$runId@payonce.local"; password = "RuntimePassword123!" } | ConvertTo-Json
    $relogin = $null
    for ($loginTry = 0; $loginTry -lt 4; $loginTry++) {
        try {
            # The first post-restart login can be slow on CPU-constrained Docker
            # Desktop hosts while the JVM and connection pools finish warming up.
            $relogin = Invoke-RestMethod -Uri "$BackendUrl/v1/auth/login" -Method Post -ContentType "application/json" -Body $loginBody -TimeoutSec 120
            if ($relogin -and $relogin.accessToken) { $script:jwt = [string]$relogin.accessToken; break }
        } catch {
            $loginStatus = $null
            if ($_.Exception.Response) { $loginStatus = $_.Exception.Response.StatusCode.value__ }
            $loginTimedOut = ($_.Exception -is [System.Net.WebException] -and $_.Exception.Status -eq [System.Net.WebExceptionStatus]::Timeout) -or ($_.Exception.Message -match 'timed out|timeout')
            if ($loginTry -lt 3 -and $loginStatus -eq 429) {
                Write-Host "Post-restart login rate limited; waiting 61s before retrying."
                Start-Sleep -Seconds 61
                continue
            }
            if ($loginTry -lt 3 -and ($loginStatus -eq 503 -or $loginStatus -eq 502 -or $loginStatus -eq 504 -or $loginTimedOut)) {
                Write-Host "Post-restart login temporarily unavailable (HTTP $loginStatus timeout=$loginTimedOut); retrying during warm-up."
                Start-Sleep -Seconds 10
                continue
            }
            throw
        }
        Start-Sleep -Seconds 3
    }
    if (-not $relogin -or -not $relogin.accessToken) { throw "Post-restart login returned no access token" }

    # Allow post-startup workers and Redis/Lettuce pools to settle before probing.
    Start-Sleep -Seconds 5

    $normalAfter = $null
    for ($i = 0; $i -lt 20; $i++) {
        try {
            $normalAfter = Get-OrderApi -BaseUrl $BackendUrl -OrderId $script:normal.OrderId
            if ($normalAfter.status -eq "PAID") { break }
        } catch { $normalAfter = $null }
        Start-Sleep -Seconds 5
    }
    if ($null -eq $normalAfter -or $normalAfter.status -ne "PAID") { throw "Normal order did not persist PAID after restart (status=$($normalAfter.status))" }

    $dupAfter = $null
    for ($i = 0; $i -lt 20; $i++) {
        try {
            $dupAfter = Get-OrderApi -BaseUrl $BackendUrl -OrderId $script:duplicate.OrderId
            if ($dupAfter.status -eq "PAID") { break }
        } catch { $dupAfter = $null }
        Start-Sleep -Seconds 5
    }
    if ($null -eq $dupAfter -or $dupAfter.status -ne "PAID") { throw "Duplicate-refund order did not persist PAID after restart (status=$($dupAfter.status))" }

    $sumAfter = $null
    for ($i = 0; $i -lt 20; $i++) {
        try {
            $sumAfter = Get-Summary -OrderId $script:duplicate.OrderId
            if ($sumAfter.Classification -eq "CONSISTENT" -and $sumAfter.Net -eq "12500" -and $sumAfter.Refunded -eq "12500") { break }
        } catch { $sumAfter = $null }
        Start-Sleep -Seconds 5
    }
    if ($null -eq $sumAfter -or $sumAfter.Classification -ne "CONSISTENT" -or $sumAfter.Net -ne "12500" -or $sumAfter.Refunded -ne "12500") {
        throw "Duplicate-refund summary did not persist correctly (classification=$($sumAfter.Classification) gross=$($sumAfter.Gross) refunded=$($sumAfter.Refunded) net=$($sumAfter.Net))"
    }

    $refundRow = $null
    for ($i = 0; $i -lt 10; $i++) {
        try { $refundRow = Psql "SELECT id || '|' || status FROM refunds WHERE id = '$($script:duplicate.RefundId)'"; if ($refundRow) { break } } catch { $refundRow = $null }
        Start-Sleep -Seconds 3
    }
    if ($refundRow -ne "$($script:duplicate.RefundId)|SUCCEEDED") { throw "Refund row did not persist after restart: $refundRow" }

    $normalProc = $null
    for ($i = 0; $i -lt 10; $i++) { try { $normalProc = Invoke-RestMethod -Uri "$ProcessorUrl/payments/$($script:normal.AttemptId)" -TimeoutSec 60; if ($normalProc) { break } } catch { $normalProc = $null }; Start-Sleep -Seconds 3 }
    if (-not $normalProc) { throw "Mock processor normal payment did not persist after restart" }
    $dupProc = $null
    for ($i = 0; $i -lt 10; $i++) { try { $dupProc = Invoke-RestMethod -Uri "$ProcessorUrl/payments/$($script:duplicate.DuplicateAttemptId)" -TimeoutSec 60; if ($dupProc) { break } } catch { $dupProc = $null }; Start-Sleep -Seconds 3 }
    if (-not $dupProc) { throw "Mock processor duplicate payment did not persist after restart" }
    return "restarted=[$($services -join ',')] normalOrder=$($script:normal.OrderId) status=$($normalAfter.status) duplicateOrder=$($script:duplicate.OrderId) status=$($dupAfter.status) summary=$($sumAfter.Classification) refund=$($refundRow) processorPaymentsPersisted=true"
}

# Guarantee every expected scenario appears in the result.
foreach ($id in $expectedIds) {
    if (-not ($script:checks | Where-Object { $_.id -eq $id })) {
        Add-RuntimeCheck -Id $id -Status "FAIL" -Detail "Scenario did not execute"
    }
}
$ordered = @()
foreach ($id in $expectedIds) { $ordered += @($script:checks | Where-Object { $_.id -eq $id } | Select-Object -First 1) }
$failed = @($ordered | Where-Object { $_.status -ne "PASS" })
$overall = if ($failed.Count -eq 0) { "PASS" } else { "FAIL" }

$output = [pscustomobject]@{
    generatedAt = (Get-Date).ToString("o")
    runId = $runId
    backendUrl = $BackendUrl
    frontendUrl = $FrontendUrl
    processorUrl = $ProcessorUrl
    overallStatus = $overall
    checks = $ordered
    evidence = [pscustomobject]@{
        normalPayment = $script:normal
        dropRecovery = $script:drop
        settleSuccess = $script:settleSuccess
        settleFailure = $script:settleFailure
        idempotency = $script:idem
        duplicateRefund = $script:duplicate
    }
}
$outDir = Split-Path -Parent $OutputFile
if ($outDir -and -not (Test-Path $outDir)) { New-Item -ItemType Directory -Path $outDir -Force | Out-Null }
$utf8NoBom = New-Object System.Text.UTF8Encoding($false)
[System.IO.File]::WriteAllText($OutputFile, ($output | ConvertTo-Json -Depth 8), $utf8NoBom)

Write-Host "=== Phase 9 Containerized Runtime Verification ==="
$ordered | Select-Object id, status, detail | Format-Table -AutoSize -Wrap
Write-Host "RUNTIME_VERIFY_RESULT=$overall"
Write-Host "Runtime evidence written to: $OutputFile"
if ($overall -eq "PASS") { exit 0 }
exit 1




