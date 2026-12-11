[CmdletBinding()]
param(
    [Parameter(Mandatory = $true)][string]$TestDatabaseUrl,
    [ValidateRange(1, 15)][int]$RedisDatabase = 15,
    [string]$Tests,
    [switch]$Verify,
    [switch]$Clean,
    [switch]$AllowDependencyDownload
)

$ErrorActionPreference = 'Stop'
if ($TestDatabaseUrl -notmatch '^jdbc:postgresql://127\.0\.0\.1:5432/dosth_helper_mobile_test_[a-z0-9_]+$') {
    throw 'Use an explicitly provisioned dedicated dosth_helper_mobile_test_* database on the existing local PostgreSQL service.'
}
if ($RedisDatabase -ne 15) {
    throw 'The guarded Helper integration tests currently require dedicated Redis logical database 15.'
}
$mavenWrapper = if ([Environment]::OSVersion.Platform -eq [PlatformID]::Win32NT) { './mvnw.cmd' } else { './mvnw' }
if (-not (Test-Path -LiteralPath $mavenWrapper)) { throw 'Run from the DOSTH backend repository root.' }

# Does not provision infrastructure, discover credentials, change persisted configuration, or clean shared data.
# The caller must reserve an empty Redis database 15 and provision the dedicated test database first.
$names = @('DOSTH_HELPER_MOBILE_TEST_URL', 'SPRING_DATASOURCE_URL', 'SPRING_DATA_REDIS_HOST',
    'SPRING_DATA_REDIS_PORT', 'SPRING_DATA_REDIS_DATABASE', 'JWT_SECRET', 'ADMIN_TOTP_ENCRYPTION_KEY',
    'DOSTH_KYC_UPLOAD_DIR', 'SPRING_DATASOURCE_HIKARI_MAXIMUM_POOL_SIZE', 'SPRING_DATASOURCE_HIKARI_MINIMUM_IDLE',
    'PAYMENT_GATEWAY_PROVIDER', 'PAYMENT_MOCK_WEBHOOK_SECRET',
    'KYC_STORAGE_CLEANUP_INITIAL_DELAY_MS', 'KYC_STORAGE_CLEANUP_DELAY_MS')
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
    # Several cached Spring contexts share the existing PostgreSQL server; bound only test client pools.
    $env:SPRING_DATASOURCE_HIKARI_MAXIMUM_POOL_SIZE = '3'
    $env:SPRING_DATASOURCE_HIKARI_MINIMUM_IDLE = '1'
    $env:JWT_SECRET = New-TestSecret
    $env:ADMIN_TOTP_ENCRYPTION_KEY = New-TestSecret
    # This runner never contacts a live payment gateway, regardless of the caller's environment.
    $env:PAYMENT_GATEWAY_PROVIDER = 'mock'
    $env:PAYMENT_MOCK_WEBHOOK_SECRET = New-TestSecret
    # Cached test contexts share the isolated DB/storage. Tests invoke cleanup explicitly;
    # defer background sweepers so another context cannot consume a failure-recovery fixture.
    $env:KYC_STORAGE_CLEANUP_INITIAL_DELAY_MS = '3600000'
    $env:KYC_STORAGE_CLEANUP_DELAY_MS = '3600000'
    $runId = [Guid]::NewGuid().ToString('N')
    $env:DOSTH_KYC_UPLOAD_DIR = Join-Path (Get-Location) "target/helper-mobile-verification/storage-$runId"
    $logDirectory = Join-Path (Get-Location) 'target/helper-mobile-verification'
    New-Item -ItemType Directory -Path $logDirectory -Force | Out-Null
    $logPath = Join-Path $logDirectory "tests-$runId.log"
    # Maven clean must not delete its own open log on Windows.
    $executionLog = Join-Path ([IO.Path]::GetTempPath()) "dosth-helper-tests-$runId.log"
    $arguments = @('-B', '-l', $executionLog)
    # Unpublished migration revisions must not repair or overwrite an earlier test schema.
    # JVM properties affect this Maven run only; DynamicPropertySource test schemas retain priority.
    $reviewSchema = 'dosth_review_' + [Guid]::NewGuid().ToString('N')
    $arguments += "-Dspring.datasource.url=$TestDatabaseUrl`?currentSchema=$reviewSchema,public"
    $arguments += "-Dspring.flyway.schemas=$reviewSchema"
    $arguments += "-Dspring.flyway.default-schema=$reviewSchema"
    if (-not $AllowDependencyDownload) { $arguments = @('-o') + $arguments }
    if ($Tests) { $arguments += "-Dtest=$Tests" }
    if ($Clean) { $arguments += 'clean' }
    $arguments += $(if ($Verify) { 'verify' } else { 'test' })
    & $mavenWrapper @arguments
    $result = $LASTEXITCODE
    New-Item -ItemType Directory -Path $logDirectory -Force | Out-Null
    Copy-Item -LiteralPath $executionLog -Destination $logPath
    Remove-Item -LiteralPath $executionLog
    Select-String -LiteralPath $logPath -Pattern 'Tests run:|BUILD SUCCESS|BUILD FAILURE|ERROR.*(Tests|Failures|Errors|Failed to execute)' |
        ForEach-Object { Write-Output $_.Line }
    Write-Output "Test execution log: $logPath"
    if ($result -ne 0) {
        Write-Output "=== SUREFIRE ERROR REPORTS ==="
        Get-ChildItem -Path "target/surefire-reports" -Filter "*.txt" -ErrorAction SilentlyContinue | ForEach-Object {
            $content = Get-Content -LiteralPath $_.FullName -Raw
            if ($content -match 'FAILURE!|ERROR!') {
                Write-Output "--- $($_.Name) ---"
                Write-Output $content
            }
        }
        Get-Content -LiteralPath $logPath | Select-String -Pattern '<<< ERROR!|<<< FAILURE!|Caused by:|AssertionFailedError' -Context 0, 3 |
            ForEach-Object { Write-Output $_ }
        throw "Maven verification failed with exit code $result. Inspect the local test log."
    }
} finally {
    foreach ($name in $names) { [Environment]::SetEnvironmentVariable($name, $previous[$name], 'Process') }
}
