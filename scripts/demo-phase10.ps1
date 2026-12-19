param(
    [string]$BaseUrl = "http://localhost:8080",
    [string]$Email = "",
    [int]$OrderCount = 20
)

$ErrorActionPreference = "Stop"

if ([string]::IsNullOrWhiteSpace($Email)) {
    $Email = Read-Host "Enter merchant email"
}
$secPass = Read-Host "Enter merchant password" -AsSecureString
$bstr = [System.Runtime.InteropServices.Marshal]::SecureStringToBSTR($secPass)
try {
    $Password = [System.Runtime.InteropServices.Marshal]::PtrToStringAuto($bstr)
} finally {
    [System.Runtime.InteropServices.Marshal]::ZeroFreeBSTR($bstr)
}

$loginBody = @{ email = $Email; password = $Password } | ConvertTo-Json
$auth = Invoke-RestMethod -Method Post -Uri "$BaseUrl/v1/auth/login" -ContentType "application/json" -Body $loginBody
$headers = @{ Authorization = "Bearer $($auth.accessToken)" }
$Password = $null

$runId = [guid]::NewGuid().ToString("N").Substring(0, 8)
Write-Output "=== PayOnce Phase 10 Risk Demonstration (runId=$runId, orders=$OrderCount) ==="

$modes = @("SUCCESS", "SUCCESS", "SUCCESS", "DROP", "SETTLE_SUCCESS", "SETTLE_FAILURE")
$amounts = @(5000, 12000, 25000, 45000, 150000, 190000)

for ($i = 1; $i -le $OrderCount; $i++) {
    $mode = $modes[($i - 1) % $modes.Count]
    $amt = $amounts[($i - 1) % $amounts.Count]
    $orderRes = Invoke-RestMethod -Method Post -Uri "$BaseUrl/v1/orders" `
        -Headers ($headers + @{ "Idempotency-Key" = "demo-$runId-ord-$i" }) `
        -ContentType "application/json" `
        -Body (@{ stallId = "demo-$runId"; amountPaise = $amt } | ConvertTo-Json)

    try {
        $null = Invoke-RestMethod -Method Post -Uri "$BaseUrl/v1/orders/$($orderRes.orderId)/attempts" `
            -Headers @{ "Idempotency-Key" = "demo-$runId-att-$i"; "X-Checkout-Token" = $orderRes.checkoutToken } `
            -ContentType "application/json" `
            -Body (@{ simulateMode = $mode } | ConvertTo-Json)
        Write-Output "[$i/$OrderCount] orderId=$($orderRes.orderId) mode=$mode amountPaise=$amt"
    } catch {
        Write-Warning "[$i/$OrderCount] Attempt submission failed for mode=${mode}: $($_.Exception.Message)"
    }

    Start-Sleep -Milliseconds 350
}

Start-Sleep -Seconds 2
$summary = Invoke-RestMethod -Uri "$BaseUrl/v1/merchant/risk/summary?days=7" -Headers $headers
Write-Output "Completed demonstration: total=$($summary.totalAssessments) completed=$($summary.completedAssessments) unavailable=$($summary.unavailableAssessments) LOW=$($summary.lowRiskAssessments) MEDIUM=$($summary.mediumRiskAssessments) HIGH=$($summary.highRiskAssessments)"
Write-Output "Open http://localhost:5173/dashboard/risk to inspect your Risk Intelligence dashboard."
