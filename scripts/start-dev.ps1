[CmdletBinding()]
param(
    [switch]$Lan,
    [string]$LanAddress,
    [switch]$AllowWorkflowRecovery,
    [switch]$AdoptExistingProject,
    [Alias('SkipMapsPrompt')][switch]$SkipMaps,
    [switch]$PromptForMapsKey,
    [switch]$PersistMapsKey,
    [switch]$ApiOnly
)

$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot 'dev-common.ps1')
$repoRoot = $script:DosthDevRoot
$envPath = Join-Path $repoRoot '.env'
$composePath = Join-Path $repoRoot 'compose.yaml'
$lanComposePath = Join-Path $repoRoot 'compose.lan.yml'

Assert-DosthDocker
$values = Read-DosthEnvFile -Path $envPath
Assert-DosthEnvSecrets -Values $values
$mapsConfiguration = Resolve-DosthMapsEnvironment -Values $values -SkipMaps:$SkipMaps -ForcePrompt:$PromptForMapsKey -PersistMapsKey:$PersistMapsKey
$values = Read-DosthEnvFile -Path $envPath

$lanAddressToBind = [string]$values['API_LAN_BIND_ADDRESS']
if ($Lan -or $LanAddress) {
    $lanAddressToBind = Resolve-DosthLanIPv4Address -RequestedAddress $LanAddress
}
elseif (-not [string]::IsNullOrWhiteSpace($lanAddressToBind) -and
        (@(Get-DosthLanIPv4Addresses) -notcontains $lanAddressToBind)) {
    Write-Warning 'The saved LAN address is no longer active. Selecting a current adapter address.'
    $lanAddressToBind = Resolve-DosthLanIPv4Address
}
if ($lanAddressToBind -ne [string]$values['API_LAN_BIND_ADDRESS']) {
    Set-DosthEnvValues -Path $envPath -Changes ([ordered]@{ API_LAN_BIND_ADDRESS = $lanAddressToBind })
    $values = Read-DosthEnvFile -Path $envPath
}

$projectName = Get-DosthDevProjectName
$composeArgs = @('--project-name', $projectName, '--env-file', $envPath, '-f', $composePath)
if (-not [string]::IsNullOrWhiteSpace($lanAddressToBind)) {
    $composeArgs += @('-f', $lanComposePath)
}
$workflowEnabled = [string]$values['HELPER_WORKFLOWS_ENABLED'] -eq 'true' -or
    [string]$values['HELPER_WORKFLOWS_AUTOMATIC_DISPATCH'] -eq 'true' -or
    [string]$values['HELPER_WORKFLOWS_FANOUT_ENABLED'] -eq 'true' -or
    [string]$values['HELPER_WORKFLOWS_LIFECYCLE_ENABLED'] -eq 'true'
$volumeName = $projectName + '_postgres_data'
$volumeNames = @(& docker volume ls --format '{{.Name}}' 2>$null)
if ($LASTEXITCODE -ne 0) {
    throw 'Could not verify whether the development database volume already exists. No service was changed.'
}
$existingDatabaseVolume = $volumeNames -contains $volumeName
if ($existingDatabaseVolume -and $workflowEnabled -and -not $AllowWorkflowRecovery) {
    throw 'This development project already has a PostgreSQL volume. Startup can run booking or outbox recovery. Review its contents, then rerun with -AllowWorkflowRecovery only if that is intended.'
}

$tagBefore = [Environment]::GetEnvironmentVariable('BACKEND_IMAGE_TAG', 'Process')
$revision = (& git -C $repoRoot rev-parse --short HEAD 2>$null).Trim()
if ($LASTEXITCODE -ne 0 -or [string]::IsNullOrWhiteSpace($revision)) {
    throw 'Could not determine the checked-out Git revision for the local API image.'
}
$env:BACKEND_IMAGE_TAG = 'dev-' + $revision

Push-Location $repoRoot
$credentialEnvironment = $null
try {
    $credentialEnvironment = Set-DosthComposeEnvironment -Values $values
    $null = & docker compose @composeArgs config --quiet 2>&1
    if ($LASTEXITCODE -ne 0) { throw 'Docker Compose configuration did not validate. Secret values were suppressed.' }

    $containerIds = @(& docker compose @composeArgs ps --all --quiet 2>$null)
    if ($LASTEXITCODE -ne 0) { throw 'Could not inspect the selected development Compose project.' }
    $ownedPorts = [System.Collections.Generic.HashSet[int]]::new()
    $hasLegacyContainers = $false
    foreach ($containerId in $containerIds) {
        if ([string]::IsNullOrWhiteSpace([string]$containerId)) { continue }
        $ownershipLabel = (& docker inspect --format '{{index .Config.Labels "com.dosth.local-dev"}}' ([string]$containerId) 2>$null | Out-String).Trim()
        if ($LASTEXITCODE -ne 0 -or $ownershipLabel -ne 'true') { $hasLegacyContainers = $true }
        foreach ($binding in @(& docker port ([string]$containerId) 2>$null)) {
            if ([string]$binding -match '->\s+.*:(\d+)\s*$') {
                [void]$ownedPorts.Add([int]$Matches[1])
            }
        }
    }
    if ($hasLegacyContainers -and -not $AdoptExistingProject) {
        throw 'Existing containers use this Compose project but are not marked as managed by the portable setup. Nothing was changed. Review .env and the existing database, then rerun with -AdoptExistingProject only if you intend to update this project.'
    }
    $listeners = [System.Net.NetworkInformation.IPGlobalProperties]::GetIPGlobalProperties().GetActiveTcpListeners()
    foreach ($port in @(8080, 5432, 6379, 5672, 15672)) {
        $inUse = @($listeners | Where-Object { $_.Port -eq $port }).Count -gt 0
        if ($inUse -and -not $ownedPorts.Contains($port)) {
            throw "Port $port is in use by another project. Nothing was pulled, built, started, stopped, or recreated."
        }
    }

    Write-Host ('Using Compose project: ' + $projectName)
    if ($ApiOnly) {
        $runningServices = @(& docker compose @composeArgs ps --status running --services 2>$null)
        if ($LASTEXITCODE -ne 0) { throw 'Could not inspect running dependency services.' }
        foreach ($service in @('db', 'redis', 'rabbitmq')) {
            if ($runningServices -notcontains $service) {
                throw 'API-only refresh requires db, redis, and rabbitmq to already be running. No service was changed.'
            }
        }
        Write-Host 'Rebuilding and refreshing only the API service; dependencies will not be recreated.'
        & docker compose @composeArgs up --no-deps --build -d --wait --wait-timeout 180 api
        if ($LASTEXITCODE -ne 0) { throw 'API-only refresh failed. PostgreSQL, Redis, and RabbitMQ were not changed.' }
    } else {
        Write-Host 'Pulling the repository PostgreSQL/PostGIS, Redis, and RabbitMQ images.'
        & docker compose @composeArgs pull db redis rabbitmq
        if ($LASTEXITCODE -ne 0) { throw 'Dependency image pull failed.' }

        Write-Host ('Building the API from this checkout (' + $revision + ').')
        & docker compose @composeArgs build api
        if ($LASTEXITCODE -ne 0) { throw 'Local API image build failed.' }

        & docker compose @composeArgs up -d --wait --wait-timeout 180
        if ($LASTEXITCODE -ne 0) { throw 'Compose startup failed. Containers were left in place for diagnosis; volumes were not removed.' }
    }

    & (Join-Path $PSScriptRoot 'check-dev.ps1') -ProjectName $projectName
    if ($LASTEXITCODE -ne 0) { throw 'Startup completed, but one or more development health checks failed.' }
} finally {
    if ($null -ne $credentialEnvironment) {
        Restore-DosthProcessEnvironment -SavedValues $credentialEnvironment
    }
    Pop-Location
    if ($null -eq $tagBefore) {
        Remove-Item Env:BACKEND_IMAGE_TAG -ErrorAction SilentlyContinue
    } else {
        $env:BACKEND_IMAGE_TAG = $tagBefore
    }
}

Write-Host 'Development stack is running.'
Write-Host 'Web API: http://localhost:8080/api/v1'
Write-Host 'Health:  http://localhost:8080/actuator/health'
Write-Host 'RabbitMQ management: http://localhost:15672'
if (-not [string]::IsNullOrWhiteSpace($lanAddressToBind)) {
    Write-Host ('Android API: http://' + $lanAddressToBind + ':8080/api/v1')
}
Write-Host ('API image: dosth-backend-team-api:dev-' + $revision)
if ($mapsConfiguration.Enabled) {
    if ($PersistMapsKey) {
        Write-Host 'Maps key is persisted in ignored .env because -PersistMapsKey was specified.'
    } else {
        Write-Host 'Maps key is held in this terminal session and was not persisted.'
    }
}
