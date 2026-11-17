# Reuses ONLY existing DOSTH services; never changes container lifecycle.
param([string]$Tests = '', [switch]$Offline, [switch]$Package)
$ErrorActionPreference = 'Stop'
Set-Location (Split-Path $PSScriptRoot -Parent)
$schema = 'kyc_test_' + [Guid]::NewGuid().ToString('N')
$names = @('SPRING_DATASOURCE_URL','SPRING_DATASOURCE_USERNAME','SPRING_DATASOURCE_PASSWORD',
    'SPRING_FLYWAY_SCHEMAS','SPRING_FLYWAY_DEFAULT_SCHEMA','SPRING_JPA_PROPERTIES_HIBERNATE_DEFAULT_SCHEMA',
    'SPRING_DATA_REDIS_HOST','SPRING_DATA_REDIS_PORT','SPRING_DATA_REDIS_DATABASE',
    'SPRING_RABBITMQ_HOST','SPRING_RABBITMQ_PORT','SPRING_RABBITMQ_USERNAME','SPRING_RABBITMQ_PASSWORD',
    'JWT_SECRET','ADMIN_TOTP_ENCRYPTION_KEY','DOSTH_KYC_UPLOAD_DIR')
$previous = @{}
foreach ($name in $names) { $previous[$name] = [Environment]::GetEnvironmentVariable($name, 'Process') }
function New-TestSecret {
    $bytes = New-Object byte[] 32
    $rng = [Security.Cryptography.RandomNumberGenerator]::Create()
    try { $rng.GetBytes($bytes); return [Convert]::ToBase64String($bytes) } finally { $rng.Dispose() }
}
$result = 1
try {
    $running = @(docker compose ps --status running --services)
    $missing = @(@('db','redis','rabbitmq') | Where-Object { $_ -notin $running })
    if ($LASTEXITCODE -ne 0 -or $missing.Count -gt 0) {
        throw 'Existing db, redis and rabbitmq services must already be running. No containers were changed.'
    }
    $configuration = docker compose config --format json | ConvertFrom-Json
    if ($LASTEXITCODE -ne 0) { throw 'Cannot read existing Compose configuration.' }
    $db = $configuration.services.db.environment
    $rabbit = $configuration.services.rabbitmq.environment
    docker compose exec -T db psql -U $db.POSTGRES_USER -d $db.POSTGRES_DB -v ON_ERROR_STOP=1 -c "CREATE SCHEMA $schema;"
    if ($LASTEXITCODE -ne 0) { throw 'Cannot create isolated test schema.' }
    $redisDatabase = -1
    foreach ($index in 1..15) {
        $size = docker compose exec -T redis redis-cli -n $index DBSIZE
        if ($LASTEXITCODE -eq 0 -and $size -eq '0') { $redisDatabase = $index; break }
    }
    if ($redisDatabase -lt 0) { throw 'No unused Redis logical database; tests were not run.' }
    $env:SPRING_DATASOURCE_URL = 'jdbc:postgresql://127.0.0.1:5432/' + $db.POSTGRES_DB + '?currentSchema=' + $schema + ',public'
    $env:SPRING_DATASOURCE_USERNAME = $db.POSTGRES_USER
    $env:SPRING_DATASOURCE_PASSWORD = $db.POSTGRES_PASSWORD
    $env:SPRING_FLYWAY_SCHEMAS = $schema
    $env:SPRING_FLYWAY_DEFAULT_SCHEMA = $schema
    $env:SPRING_JPA_PROPERTIES_HIBERNATE_DEFAULT_SCHEMA = $schema
    $env:SPRING_DATA_REDIS_HOST = '127.0.0.1'
    $env:SPRING_DATA_REDIS_PORT = '6379'
    $env:SPRING_DATA_REDIS_DATABASE = [string]$redisDatabase
    $env:SPRING_RABBITMQ_HOST = '127.0.0.1'
    $env:SPRING_RABBITMQ_PORT = '5672'
    $env:SPRING_RABBITMQ_USERNAME = $rabbit.RABBITMQ_DEFAULT_USER
    $env:SPRING_RABBITMQ_PASSWORD = $rabbit.RABBITMQ_DEFAULT_PASS
    $env:JWT_SECRET = New-TestSecret
    $env:ADMIN_TOTP_ENCRYPTION_KEY = New-TestSecret
    $env:DOSTH_KYC_UPLOAD_DIR = Join-Path (Get-Location) ('target/kyc-test-storage/' + $schema)
    New-Item -ItemType Directory -Force -Path target | Out-Null
    $log = "target/$schema.log"
    $mavenArgs = @('-B', '-l', $log)
    if ($Offline) { $mavenArgs += '-o' }
    if ($Tests) { $mavenArgs += "-Dtest=$Tests" }
    if ($Package) { $mavenArgs += 'verify' } else { $mavenArgs += 'test' }
    & .\mvnw.cmd @mavenArgs
    $result = $LASTEXITCODE
    Select-String -Path $log -Pattern 'Tests run:|BUILD SUCCESS|BUILD FAILURE|^\[ERROR\]' | ForEach-Object { $_.Line }
    Write-Output "Verification log: $log"
    Write-Output "Isolated schema retained for inspection: $schema (business tables untouched)."
} finally {
    foreach ($name in $names) { [Environment]::SetEnvironmentVariable($name, $previous[$name], 'Process') }
}
exit $result
