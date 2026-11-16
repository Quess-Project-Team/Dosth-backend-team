param(
    [string]$Tests = '',
    [switch]$Offline,
    [switch]$Package
)
$ErrorActionPreference = 'Stop'
Set-Location (Split-Path $PSScriptRoot -Parent)
$project = 'dosth-kyc-test-' + [Guid]::NewGuid().ToString('N').Substring(0, 10)
$compose = @('compose', '-p', $project, '-f', 'compose.kyc-test.yaml')
$names = @('DOSTH_KYC_TEST_PASSWORD','SPRING_DATASOURCE_URL','SPRING_DATASOURCE_USERNAME',
    'SPRING_DATASOURCE_PASSWORD','SPRING_DATA_REDIS_HOST','SPRING_DATA_REDIS_PORT',
    'SPRING_RABBITMQ_HOST','SPRING_RABBITMQ_PORT','SPRING_RABBITMQ_USERNAME',
    'SPRING_RABBITMQ_PASSWORD','JWT_SECRET','ADMIN_TOTP_ENCRYPTION_KEY','DOSTH_KYC_UPLOAD_DIR')
$previous = @{}
foreach ($name in $names) { $previous[$name] = [Environment]::GetEnvironmentVariable($name, 'Process') }
$result = 1
function New-TestSecret {
    $bytes = New-Object byte[] 32
    $rng = [Security.Cryptography.RandomNumberGenerator]::Create()
    try { $rng.GetBytes($bytes); return [Convert]::ToBase64String($bytes) } finally { $rng.Dispose() }
}
try {
    $env:DOSTH_KYC_TEST_PASSWORD = [Guid]::NewGuid().ToString('N')
    docker @compose up -d --wait --wait-timeout 180
    if ($LASTEXITCODE -ne 0) { throw 'Isolated test infrastructure failed to start.' }
    function Get-Port([string]$service, [int]$port) {
        $binding = docker @compose port $service $port
        if ($LASTEXITCODE -ne 0 -or $binding -notmatch ':(\d+)$') { throw 'Cannot resolve isolated service port.' }
        return $Matches[1]
    }
    $env:SPRING_DATASOURCE_URL = 'jdbc:postgresql://127.0.0.1:' + (Get-Port 'db' 5432) + '/dosth_kyc_test'
    $env:SPRING_DATASOURCE_USERNAME = 'kyc_test'
    $env:SPRING_DATASOURCE_PASSWORD = $env:DOSTH_KYC_TEST_PASSWORD
    $env:SPRING_DATA_REDIS_HOST = '127.0.0.1'
    $env:SPRING_DATA_REDIS_PORT = Get-Port 'redis' 6379
    $env:SPRING_RABBITMQ_HOST = '127.0.0.1'
    $env:SPRING_RABBITMQ_PORT = Get-Port 'rabbitmq' 5672
    $env:SPRING_RABBITMQ_USERNAME = 'kyc_test'
    $env:SPRING_RABBITMQ_PASSWORD = $env:DOSTH_KYC_TEST_PASSWORD
    $env:JWT_SECRET = New-TestSecret
    $env:ADMIN_TOTP_ENCRYPTION_KEY = New-TestSecret
    $env:DOSTH_KYC_UPLOAD_DIR = Join-Path (Get-Location) ('target/kyc-test-storage/' + $project)
    New-Item -ItemType Directory -Force -Path target | Out-Null
    $log = "target/$project.log"
    $mavenArgs = @('-B', '-l', $log)
    if ($Offline) { $mavenArgs += '-o' }
    if ($Tests) { $mavenArgs += "-Dtest=$Tests" }
    if ($Package) { $mavenArgs += 'verify' } else { $mavenArgs += 'test' }
    & .\mvnw.cmd @mavenArgs
    $result = $LASTEXITCODE
    Select-String -Path $log -Pattern 'Tests run:|BUILD SUCCESS|BUILD FAILURE|^\[ERROR\]' | ForEach-Object { $_.Line }
    Write-Output "Verification log: $log"
} finally {
    docker @compose down --remove-orphans
    foreach ($name in $names) { [Environment]::SetEnvironmentVariable($name, $previous[$name], 'Process') }
}
exit $result
