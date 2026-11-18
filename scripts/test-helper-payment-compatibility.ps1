[CmdletBinding()]
param([Parameter(Mandatory=$true)][string]$TestDatabaseUrl)
$ErrorActionPreference='Stop'
$paymentCommit='0d143e1a994fcbaf7ec6ff08cff9bd55bf15dcef'
$baseCommit='50f1458cebf8a6e4f6452cb6c9b066f6bb1d1085'
if($TestDatabaseUrl -notmatch '^jdbc:postgresql://127\.0\.0\.1:5432/dosth_helper_mobile_test_[a-z0-9_]+$'){throw 'A dedicated existing Helper test database is required.'}
$repo=(Get-Location).Path
if((& git branch --show-current) -ne 'feat/helper-mobile-backend-complete'){throw 'Unexpected working branch.'}
& git cat-file -e "$paymentCommit`:src/main/resources/db/migration/V7__create_payments_and_ledger_schema.sql"
if($LASTEXITCODE -ne 0){throw 'The verified payment PR object must already be fetched for read-only review.'}
$review=Join-Path $repo ('target/helper-payment-review-'+[Guid]::NewGuid().ToString('N'))
New-Item -ItemType Directory -Path $review | Out-Null
$archive=Join-Path $review 'payment-source.zip'
& git archive --format=zip "--output=$archive" $paymentCommit pom.xml mvnw mvnw.cmd .mvn src
if($LASTEXITCODE -ne 0){throw 'Unable to export the pinned PR source.'}
Expand-Archive -LiteralPath $archive -DestinationPath $review
# Preserve every original PR source/test/migration byte, including V7. No checkout, merge or cherry-pick.
$protected=@{}
foreach($path in (& git ls-tree -r --name-only $paymentCommit src)){
    $protected[$path]=(Get-FileHash -LiteralPath (Join-Path $review $path) -Algorithm SHA256).Hash
}
$own=@(& git diff --name-only $baseCommit)
foreach($path in $own){
    if($path -ne 'pom.xml' -and -not $path.StartsWith('src/') -and -not $path.StartsWith('scripts/')){throw "Unexpected Helper review path: $path"}
    if($protected.ContainsKey($path)){throw "Helper overlay would replace a payment PR file: $path"}
    $destination=Join-Path $review $path
    New-Item -ItemType Directory -Path (Split-Path $destination -Parent) -Force | Out-Null
    Copy-Item -LiteralPath (Join-Path $repo $path) -Destination $destination
}
# Use the local guarded runner, including changes still under review in this test-only script phase.
New-Item -ItemType Directory -Path (Join-Path $review 'scripts') -Force | Out-Null
Copy-Item -LiteralPath (Join-Path $repo 'scripts/test-helper-mobile.ps1') -Destination (Join-Path $review 'scripts/test-helper-mobile.ps1')
Push-Location $review
$previousProvider=[Environment]::GetEnvironmentVariable('PAYMENT_GATEWAY_PROVIDER','Process')
$previousWebhook=[Environment]::GetEnvironmentVariable('PAYMENT_MOCK_WEBHOOK_SECRET','Process')
try{
    $env:PAYMENT_GATEWAY_PROVIDER='mock'
    $env:PAYMENT_MOCK_WEBHOOK_SECRET=[Guid]::NewGuid().ToString('N')+[Guid]::NewGuid().ToString('N')
    # The standalone projection HTTP contract intentionally yields to Kuna's canonical ledger DTO.
    # Exercise that integration plus all his unmodified payment tests; the full branch suite runs separately.
    & ./scripts/test-helper-mobile.ps1 -TestDatabaseUrl $TestDatabaseUrl -Verify -Tests 'HelperWorkflowIntegrationTest,HelperMessagingIntegrationTest,BillCalculatorTest,PaymentConcurrencyIntegrationTest,PaymentConfigValidatorTest,PaymentGatewayTest,PaymentIntegrationTest,PaymentSplitCalculatorTest'
}finally{
    [Environment]::SetEnvironmentVariable('PAYMENT_GATEWAY_PROVIDER',$previousProvider,'Process')
    [Environment]::SetEnvironmentVariable('PAYMENT_MOCK_WEBHOOK_SECRET',$previousWebhook,'Process')
    Pop-Location
    foreach($path in $protected.Keys){
        if((Get-FileHash -LiteralPath (Join-Path $review $path) -Algorithm SHA256).Hash -ne $protected[$path]){throw "Protected payment PR file changed in review export: $path"}
    }
    Write-Output "Pinned PR source preserved byte-for-byte. Review build: $review"
}
