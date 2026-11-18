[CmdletBinding()]
param(
    [Parameter(Mandatory = $true)][string]$TestDatabaseUrl,
    [ValidateRange(1, 15)][int]$RedisDatabase = 15,
    [string]$Tests,
    [switch]$Verify
)

$ErrorActionPreference = 'Stop'
if ($TestDatabaseUrl -notmatch '^jdbc:postgresql://127\.0\.0\.1:5432/dosth_helper_mobile_test_[a-z0-9_]+$') {
    throw 'Use an explicitly provisioned dedicated dosth_helper_mobile_test_* database on the existing local PostgreSQL service.'
}
if ($RedisDatabase -ne 15) {
    throw 'The guarded Helper integration tests currently require dedicated Redis logical database 15.'
}
if (-not (Test-Path -LiteralPath './mvnw.cmd')) { throw 'Run from the DOSTH backend repository root.' }

# Does not provision infrastructure, discover credentials, change persisted configuration, or clean shared data.
# The caller must reserve an empty Redis database 15 and provision the dedicated test database first.
$names = @('DOSTH_HELPER_MOBILE_TEST_URL', 'SPRING_DATASOURCE_URL', 'SPRING_DATA_REDIS_HOST',
    'SPRING_DATA_REDIS_PORT', 'SPRING_DATA_REDIS_DATABASE', 'JWT_SECRET', 'ADMIN_TOTP_ENCRYPTION_KEY',
    'DOSTH_KYC_UPLOAD_DIR')
$previous = @{}
foreach ($name in $names) { $previous[$name] = [Environment]::GetEnvironmentVariable($name, 'Process') }
function New-TestSecret {
    $bytes = New-Object byte[] 32
    $generator = [Security.Cryptography.RandomNumberGenerator]::Create()
    try { $generator.GetBytes($bytes); return [Convert]::ToBase64String($bytes) }
    finally { $generator.Dispose() }
}
try {
    $env:DOSTH_HELPER_MOBILE_TEST_URL = $TestDatabaseUrl
    $env:SPRING_DATASOURCE_URL = $TestDatabaseUrl
    $env:SPRING_DATA_REDIS_HOST = '127.0.0.1'
    $env:SPRING_DATA_REDIS_PORT = '6379'
    $env:SPRING_DATA_REDIS_DATABASE = [string]$RedisDatabase
    $env:JWT_SECRET = New-TestSecret
    $env:ADMIN_TOTP_ENCRYPTION_KEY = New-TestSecret
    $runId = [Guid]::NewGuid().ToString('N')
    $env:DOSTH_KYC_UPLOAD_DIR = Join-Path (Get-Location) "target/helper-mobile-verification/storage-$runId"
    $logDirectory = Join-Path (Get-Location) 'target/helper-mobile-verification'
    New-Item -ItemType Directory -Path $logDirectory -Force | Out-Null
    $logPath = Join-Path $logDirectory "tests-$runId.log"
    $arguments = @('-o', '-B', '-l', $logPath)
    if ($Tests) { $arguments += "-Dtest=$Tests" }
    $arguments += $(if ($Verify) { 'verify' } else { 'test' })
    & ./mvnw.cmd @arguments
    $result = $LASTEXITCODE
    Select-String -LiteralPath $logPath -Pattern 'Tests run:|BUILD SUCCESS|BUILD FAILURE|ERROR.*(Tests|Failures|Errors|Failed to execute)' |
        ForEach-Object { Write-Output $_.Line }
    Write-Output "Test execution log: $logPath"
    if ($result -ne 0) { throw "Maven verification failed with exit code $result. Inspect the local test log." }
} finally {
    foreach ($name in $names) { [Environment]::SetEnvironmentVariable($name, $previous[$name], 'Process') }
}
