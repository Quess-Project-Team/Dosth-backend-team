[CmdletBinding()]
param(
    [switch]$BookingDev,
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
$volumeNames = @(Invoke-DosthDockerRead -Arguments @('volume', 'ls', '--format', '{{.Name}}'))
$existingPersistentVolume = $false
foreach ($volumeSuffix in @('_postgres_data', '_redis_data', '_rabbitmq_data')) {
    if ($volumeNames -contains ($projectName + $volumeSuffix)) {
        $existingPersistentVolume = $true
    }
}

$secretNames = @('DB_PASSWORD', 'RABBITMQ_PASSWORD', 'JWT_SECRET', 'ADMIN_TOTP_ENCRYPTION_KEY')
$missingNames = @($secretNames | Where-Object {
    [string]::IsNullOrWhiteSpace([string]$values[$_]) -or $values[$_] -eq 'GENERATED_BY_SETUP_SCRIPT'
})
$recovered = if ($existingPersistentVolume -and $missingNames.Count -gt 0) {
    Get-DosthProjectCredentials -ProjectName $projectName
} else { [ordered]@{} }
foreach ($name in $secretNames) {
    $current = [string]$values[$name]
    if ($missingNames -contains $name) {
        if ($existingPersistentVolume) {
            $existing = [string]$recovered[$name]
            if ([string]::IsNullOrWhiteSpace($existing) -or $existing -eq 'GENERATED_BY_SETUP_SCRIPT') {
                throw "$name could not be recovered from the existing local Docker project. No credential was generated for its persistent volumes."
            }
            # The existing dotenv reader/writer supports these literals losslessly.
            # Refuse values needing escaping instead of silently changing a password.
            if ($existing -cnotmatch '^[A-Za-z0-9_./+=:@%!?-]+$') {
                throw "$name requires manual dotenv escaping. No credentials were changed."
            }
            $changes[$name] = $existing
        } elseif ($name -in @('DB_PASSWORD', 'RABBITMQ_PASSWORD')) {
            $changes[$name] = New-DosthHexSecret
        } else {
            $changes[$name] = New-DosthBase64Secret
        }
    }
    elseif ($null -ne $recovered[$name] -and $current -cne [string]$recovered[$name]) {
        throw "$name in .env conflicts with the existing project. No credentials were changed."
    }
}
# Validate every candidate before writing any recovered values.
$candidateValues = [ordered]@{}
foreach ($name in $values.Keys) { $candidateValues[$name] = $values[$name] }
foreach ($name in $changes.Keys) { $candidateValues[$name] = $changes[$name] }
Assert-DosthEnvSecrets -Values $candidateValues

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
    if ($BookingDev) {
        $composeArgs += @('-f', (Join-Path $repoRoot 'compose.booking-dev.yml'))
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
