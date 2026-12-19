[CmdletBinding()]
param(
    [switch]$Lan,
    [string]$LanAddress,
    [Alias('SkipMapsPrompt')][switch]$SkipMaps,
    [switch]$PromptForMapsKey,
    [switch]$PersistMapsKey
)

$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot 'dev-common.ps1')
$repoRoot = $script:DosthDevRoot
$envPath = Join-Path $repoRoot '.env'
$examplePath = Join-Path $repoRoot '.env.example'

Assert-DosthDocker
if (-not (Test-Path -LiteralPath $examplePath -PathType Leaf)) {
    throw '.env.example is missing from this checkout.'
}
$ignoreLines = Get-Content -LiteralPath (Join-Path $repoRoot '.gitignore') -ErrorAction Stop
if (-not ($ignoreLines | Where-Object { $_.Trim() -eq '.env' })) {
    throw '.gitignore must ignore the generated .env before local secrets are written.'
}

$createdEnv = -not (Test-Path -LiteralPath $envPath -PathType Leaf)
if ($createdEnv) {
    Copy-Item -LiteralPath $examplePath -Destination $envPath
    Write-Host 'Created ignored local .env from .env.example.'
}
$values = Read-DosthEnvFile -Path $envPath
$changes = [ordered]@{}

$projectName = Get-DosthDevProjectName
$volumeNames = @(& docker volume ls --format '{{.Name}}' 2>$null)
if ($LASTEXITCODE -ne 0) {
    throw 'Could not verify existing Docker volumes. No credentials were generated or changed.'
}
$existingPersistentVolume = $false
foreach ($volumeSuffix in @('_postgres_data', '_redis_data', '_rabbitmq_data')) {
    if ($volumeNames -contains ($projectName + $volumeSuffix)) {
        $existingPersistentVolume = $true
    }
}

foreach ($name in @('DB_PASSWORD', 'RABBITMQ_PASSWORD')) {
    $current = [string]$values[$name]
    if ([string]::IsNullOrWhiteSpace($current) -or $current -eq 'GENERATED_BY_SETUP_SCRIPT') {
        if ($existingPersistentVolume) {
            $service = if ($name -eq 'DB_PASSWORD') { 'db' } else { 'rabbitmq' }
            $containerVariable = if ($name -eq 'DB_PASSWORD') { 'POSTGRES_PASSWORD' } else { 'RABBITMQ_DEFAULT_PASS' }
            $existing = Get-DosthContainerEnvValue -ProjectName $projectName -ServiceName $service -VariableName $containerVariable
            if ([string]::IsNullOrWhiteSpace($existing)) {
                throw "$name could not be recovered from the existing local Docker project. No credential was generated for its persistent volumes."
            }
            $changes[$name] = $existing
        } else {
            $changes[$name] = New-DosthHexSecret
        }
    }
}
foreach ($name in @('JWT_SECRET', 'ADMIN_TOTP_ENCRYPTION_KEY')) {
    $current = [string]$values[$name]
    if ([string]::IsNullOrWhiteSpace($current) -or $current -eq 'GENERATED_BY_SETUP_SCRIPT') {
        if ($existingPersistentVolume) {
            $existing = Get-DosthContainerEnvValue -ProjectName $projectName -ServiceName 'api' -VariableName $name
            if (-not (Test-DosthBase64Secret $existing)) {
                throw "$name could not be recovered from the existing local Docker project. Restore the existing key before setup; it was not regenerated."
            }
            $changes[$name] = $existing
        } else {
            $changes[$name] = New-DosthBase64Secret
        }
    }
    elseif (-not (Test-DosthBase64Secret $current)) {
        throw "$name in .env is invalid. No credentials were changed; restore the original value before continuing."
    }
}

if ($Lan -or $LanAddress) {
    $selectedAddress = Resolve-DosthLanIPv4Address -RequestedAddress $LanAddress
    $changes['API_LAN_BIND_ADDRESS'] = $selectedAddress
    Write-Host 'LAN mode configured for the current active adapter.'
}
elseif (-not [string]::IsNullOrWhiteSpace([string]$values['API_LAN_BIND_ADDRESS']) -and
        (@(Get-DosthLanIPv4Addresses) -notcontains [string]$values['API_LAN_BIND_ADDRESS'])) {
    Write-Warning 'The saved LAN address is no longer active. Selecting a current adapter address.'
    $changes['API_LAN_BIND_ADDRESS'] = Resolve-DosthLanIPv4Address
}

if ($changes.Count -gt 0) {
    Set-DosthEnvValues -Path $envPath -Changes $changes
}
$values = Read-DosthEnvFile -Path $envPath
Assert-DosthEnvSecrets -Values $values
$mapsConfiguration = Resolve-DosthMapsEnvironment -Values $values -SkipMaps:$SkipMaps -ForcePrompt:$PromptForMapsKey -PersistMapsKey:$PersistMapsKey
$values = Read-DosthEnvFile -Path $envPath

$busyPorts = @(
    [System.Net.NetworkInformation.IPGlobalProperties]::GetIPGlobalProperties().GetActiveTcpListeners() |
        ForEach-Object { $_.Port }
)
foreach ($port in @(8080, 5432, 6379, 5672, 15672)) {
    if ($busyPorts -contains $port) {
        Write-Warning "Port $port is currently in use. start-dev.ps1 will stop before changing services if the port is owned by another project."
    }
}

Push-Location $repoRoot
$credentialEnvironment = $null
try {
    $credentialEnvironment = Set-DosthComposeEnvironment -Values $values
    $composeArgs = @(
        '--project-name', (Get-DosthDevProjectName),
        '--env-file', $envPath,
        '-f', (Join-Path $repoRoot 'compose.yaml')
    )
    if (-not [string]::IsNullOrWhiteSpace([string]$values['API_LAN_BIND_ADDRESS'])) {
        $composeArgs += @('-f', (Join-Path $repoRoot 'compose.lan.yml'))
    }
    $composeArgs += @('config', '--quiet')
    $null = & docker compose @composeArgs 2>&1
    if ($LASTEXITCODE -ne 0) {
        throw 'Docker Compose configuration did not validate. Secret values were suppressed.'
    }
} finally {
    if ($null -ne $credentialEnvironment) {
        Restore-DosthProcessEnvironment -SavedValues $credentialEnvironment
    }
    Pop-Location
}

Write-Host 'Local environment is ready. Durable development credentials remain in the ignored .env file.'
Write-Host 'No services were started and no existing volumes were changed.'
if ($mapsConfiguration.Enabled) {
    if ($PersistMapsKey) {
        Write-Host 'Maps is enabled; its key was explicitly saved to ignored .env. Provider permissions are not tested here.'
    } else {
        Write-Host 'Maps is enabled; its key remains in this terminal session. Provider permissions are not tested here.'
    }
} else {
    Write-Host 'Maps is disabled for this terminal session; PostGIS direct-distance fallback remains available.'
}
Write-Host ('Compose project: ' + (Get-DosthDevProjectName))
