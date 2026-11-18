[CmdletBinding()]
param(
    [Parameter(Mandatory = $true)]
    [string]$OrderId,

    [Parameter(Mandatory = $true)]
    [string]$PaymentId,

    [Parameter(Mandatory = $true)]
    [long]$AmountPaise,

    [Parameter(Mandatory = $false)]
    [string]$EventId,

    [Parameter(Mandatory = $false)]
    [string]$Event = "payment.captured",

    [Parameter(Mandatory = $false)]
    [string]$BaseUrl = "http://localhost:8080",

    [Parameter(Mandatory = $false)]
    [switch]$Replay
)

Set-StrictMode -Version Latest
$ErrorActionPreference = "Stop"

if (-not $EventId) {
    $EventId = "evt_sim_" + [Guid]::NewGuid().ToString("N")
}

$secret = $env:PAYMENT_MOCK_WEBHOOK_SECRET
if (-not $secret) {
    $secret = "dosth_mock_webhook_secret_dev_only"
}

# Construct the webhook payload JSON (standard Razorpay structure)
$payloadObj = [ordered]@{
    event = $Event
    payload = [ordered]@{
        payment = [ordered]@{
            entity = [ordered]@{
                id                = $PaymentId
                order_id          = $OrderId
                amount            = $AmountPaise
                currency          = "INR"
                status            = if ($Event -eq "payment.failed") { "failed" } else { "captured" }
                method            = "upi"
                fee               = [long][Math]::Round($AmountPaise * 0.02)
                tax               = [long][Math]::Round($AmountPaise * 0.02 * 0.18)
                error_description = if ($Event -eq "payment.failed") { "Simulated payment failure" } else { $null }
            }
        }
    }
}

$payloadJson = $payloadObj | ConvertTo-Json -Depth 10 -Compress
$payloadBytes = [System.Text.Encoding]::UTF8.GetBytes($payloadJson)

# Compute HMAC-SHA256 signature in lowercase hex
$hmac = New-Object System.Security.Cryptography.HMACSHA256
$hmac.Key = [System.Text.Encoding]::UTF8.GetBytes($secret)
$signatureBytes = $hmac.ComputeHash($payloadBytes)
$signatureHex = -join ($signatureBytes | ForEach-Object { $_.ToString("x2") })

$endpoint = "$($BaseUrl.TrimEnd('/'))/api/v1/payments/webhook"
$headers = @{
    "Content-Type"         = "application/json"
    "X-Razorpay-Signature" = $signatureHex
    "X-Razorpay-Event-Id"  = $EventId
}

Write-Host "Sending webhook event: $Event (EventId: $EventId)" -ForegroundColor Cyan
Write-Host "Target URL: $endpoint"
Write-Host "Order ID:   $OrderId"
Write-Host "Payment ID: $PaymentId"
Write-Host "Amount:     $AmountPaise paise"

try {
    $response = Invoke-RestMethod -Method Post -Uri $endpoint -Headers $headers -Body $payloadBytes
    Write-Host "Initial webhook delivered successfully: $($response | ConvertTo-Json -Compress)" -ForegroundColor Green
} catch {
    Write-Error "Failed to deliver webhook: $_"
    throw
}

if ($Replay) {
    Write-Host "`nReplaying identical webhook (verifying idempotency)..." -ForegroundColor Yellow
    try {
        $replayResponse = Invoke-RestMethod -Method Post -Uri $endpoint -Headers $headers -Body $payloadBytes
        Write-Host "Replay webhook delivered successfully (deduplicated): $($replayResponse | ConvertTo-Json -Compress)" -ForegroundColor Green
    } catch {
        Write-Error "Failed to deliver replay webhook: $_"
        throw
    }
}
