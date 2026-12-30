[CmdletBinding()]
param(
    [Parameter(Mandatory = $true)][string]$TestDatabaseUrl,
    [string]$TestDatabaseUsername,
    [ValidateRange(1, 15)][int]$RedisDatabase = 15,
    [ValidateRange(1, 65535)][int]$RedisPort = 6379,
    [ValidateRange(1, 65535)][int]$RabbitMqPort = 5672,
    [string]$PostgresContainerName,
    [string]$RedisContainerName,
    [string]$RabbitMqContainerName,
    [string]$TestIsolationLabel,
    [string]$MavenExecutable,
    [string]$Tests,
    [switch]$Verify,
    [switch]$Clean,
    [switch]$AllowDependencyDownload
)

$ErrorActionPreference = 'Stop'
$databaseUrlMatch = [regex]::Match($TestDatabaseUrl,
    '^jdbc:postgresql://127\.0\.0\.1:(?<port>[0-9]{1,5})/(?<database>dosth_helper_mobile_test_[a-z0-9_]+)$')
if (-not $databaseUrlMatch.Success -or [int]$databaseUrlMatch.Groups['port'].Value -gt 65535) {
    throw 'Use a loopback URL for an explicitly provisioned dedicated dosth_helper_mobile_test_* database.'
}
$databasePort = [int]$databaseUrlMatch.Groups['port'].Value
$databaseName = $databaseUrlMatch.Groups['database'].Value
if ($databasePort -ne 5432 -and -not $PostgresContainerName) {
    throw 'A non-default PostgreSQL port requires its dedicated container name and isolation label.'
}
if ($RedisPort -ne 6379 -and -not $RedisContainerName) {
    throw 'A non-default Redis port requires its dedicated container name and isolation label.'
}
if ($RabbitMqPort -ne 5672 -and -not $RabbitMqContainerName) {
    throw 'A non-default RabbitMQ port requires its dedicated container name and isolation label.'
}
if (($PostgresContainerName -or $RedisContainerName -or $RabbitMqContainerName) -and
        [string]::IsNullOrWhiteSpace($TestIsolationLabel)) {
    throw 'Named test containers require their explicit isolation label.'
}
$mavenCommand = if ($MavenExecutable) {
    $MavenExecutable
} else {
    if ([Environment]::OSVersion.Platform -eq [PlatformID]::Win32NT) { './mvnw.cmd' } else { './mvnw' }
}
if (-not (Test-Path -LiteralPath $mavenCommand)) { throw 'Run from the DOSTH backend repository root and provide an available Maven executable if the wrapper cannot start.' }

function Assert-IsolatedContainer {
    param([string]$Name, [int]$InternalPort, [int]$HostPort, [string]$IsolationLabel)
    if (-not $Name) { return }
    $labelsJson = docker inspect --format '{{json .Config.Labels}}' $Name
    if ($LASTEXITCODE -ne 0) { throw "Cannot inspect the requested test container $Name." }
    $labels = $labelsJson | ConvertFrom-Json
    if ($labels.'com.dosth.test.isolation' -ne $IsolationLabel) {
        throw "Container $Name does not have the requested test isolation label."
    }
    $publishedPorts = docker port $Name "$InternalPort/tcp"
    if ($LASTEXITCODE -ne 0 -or $publishedPorts -notcontains "127.0.0.1:$HostPort") {
        throw "Container $Name is not published on the expected loopback port $HostPort."
    }
}

Assert-IsolatedContainer $PostgresContainerName 5432 $databasePort $TestIsolationLabel
Assert-IsolatedContainer $RedisContainerName 6379 $RedisPort $TestIsolationLabel
Assert-IsolatedContainer $RabbitMqContainerName 5672 $RabbitMqPort $TestIsolationLabel

if ($RabbitMqContainerName) {
    if ([string]::IsNullOrWhiteSpace($env:SPRING_RABBITMQ_USERNAME) -or
            [string]::IsNullOrWhiteSpace($env:SPRING_RABBITMQ_PASSWORD)) {
        throw 'Named RabbitMQ tests require process-scoped test credentials.'
    }
    docker exec $RabbitMqContainerName rabbitmq-diagnostics -q ping | Out-Null
    if ($LASTEXITCODE -ne 0) { throw 'The selected isolated RabbitMQ container is not ready.' }
}

if ($PostgresContainerName) {
    if ([string]::IsNullOrWhiteSpace($TestDatabaseUsername) -or
            [string]::IsNullOrWhiteSpace($env:SPRING_DATASOURCE_PASSWORD)) {
        throw 'Named PostgreSQL tests require an explicit test database username and a process-scoped datasource password.'
    }
    $databaseIdentity = docker exec $PostgresContainerName psql -U $TestDatabaseUsername -d $databaseName -Atqc 'SELECT current_database() || ''|'' || current_schema()'
    if ($LASTEXITCODE -ne 0 -or $databaseIdentity.Trim() -ne "$databaseName|public") {
        throw 'The selected PostgreSQL container does not expose the expected test database in the public schema.'
    }
    $postgisAvailable = docker exec $PostgresContainerName psql -U $TestDatabaseUsername -d $databaseName -Atqc "SELECT count(*) FROM pg_available_extensions WHERE name='postgis'"
    if ($LASTEXITCODE -ne 0 -or $postgisAvailable.Trim() -ne '1') {
        throw 'The selected test database image does not provide the PostGIS extension.'
    }
}

# Does not provision infrastructure, discover secrets, change persisted configuration, or clean data.
# A caller must provision the dedicated database and reserve an empty Redis logical database first.
$redisKeyCount = if ($RedisContainerName) {
    docker exec $RedisContainerName redis-cli -n $RedisDatabase DBSIZE
} else {
    docker compose exec -T redis redis-cli -n $RedisDatabase DBSIZE
}
if ($LASTEXITCODE -ne 0 -or $redisKeyCount.Trim() -ne '0') {
    throw "Redis logical database $RedisDatabase must be empty; existing keys are never flushed."
}
$names = @('DOSTH_HELPER_MOBILE_TEST_URL', 'SPRING_DATASOURCE_URL', 'SPRING_DATA_REDIS_HOST',
    'SPRING_DATASOURCE_USERNAME', 'SPRING_DATASOURCE_PASSWORD', 'SPRING_FLYWAY_ENABLED',
    'SPRING_FLYWAY_LOCATIONS', 'SPRING_FLYWAY_DEFAULT_SCHEMA', 'SPRING_DATA_REDIS_PORT',
    'SPRING_DATA_REDIS_DATABASE', 'SPRING_RABBITMQ_HOST', 'SPRING_RABBITMQ_PORT',
    'SPRING_RABBITMQ_USERNAME', 'SPRING_RABBITMQ_PASSWORD', 'JWT_SECRET', 'ADMIN_TOTP_ENCRYPTION_KEY',
    'DOSTH_KYC_UPLOAD_DIR', 'DOSTH_PROFILE_UPLOAD_DIR', 'SPRING_DATASOURCE_HIKARI_MAXIMUM_POOL_SIZE', 'SPRING_DATASOURCE_HIKARI_MINIMUM_IDLE',
    'DOSTH_KYC_PROFILE_PHOTO_REQUIRED',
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
    if ($TestDatabaseUsername) { $env:SPRING_DATASOURCE_USERNAME = $TestDatabaseUsername }
    $env:SPRING_FLYWAY_ENABLED = 'true'
    $env:SPRING_FLYWAY_LOCATIONS = 'classpath:db/migration'
    $env:SPRING_FLYWAY_DEFAULT_SCHEMA = 'public'
    $env:SPRING_DATA_REDIS_HOST = '127.0.0.1'
    $env:SPRING_DATA_REDIS_PORT = [string]$RedisPort
    $env:SPRING_DATA_REDIS_DATABASE = [string]$RedisDatabase
    $env:SPRING_RABBITMQ_HOST = '127.0.0.1'
    $env:SPRING_RABBITMQ_PORT = [string]$RabbitMqPort
    $env:DOSTH_KYC_PROFILE_PHOTO_REQUIRED = 'false'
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
    $env:DOSTH_PROFILE_UPLOAD_DIR = Join-Path (Get-Location) "target/helper-mobile-verification/storage-$runId/profile-pictures"
    $logDirectory = Join-Path (Get-Location) 'target/helper-mobile-verification'
    New-Item -ItemType Directory -Path $logDirectory -Force | Out-Null
    $logPath = Join-Path $logDirectory "tests-$runId.log"
    # Maven clean must not delete its own open log on Windows.
    $executionLog = Join-Path ([IO.Path]::GetTempPath()) "dosth-helper-tests-$runId.log"
    $arguments = @('-B', '-l', $executionLog)
    if (-not $AllowDependencyDownload) { $arguments = @('-o') + $arguments }
    if ($Tests) { $arguments += "-Dtest=$Tests" }
    if ($Clean) { $arguments += 'clean' }
    $arguments += $(if ($Verify) { 'verify' } else { 'test' })
    & $mavenCommand @arguments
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
