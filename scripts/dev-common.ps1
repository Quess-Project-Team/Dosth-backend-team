$script:DosthDevRoot = Split-Path -Parent $PSScriptRoot

function Read-DosthEnvFile {
    param([Parameter(Mandatory = $true)][string]$Path)
    if (-not (Test-Path -LiteralPath $Path -PathType Leaf)) {
        throw 'Local .env is missing. Run .\scripts\setup-dev.ps1 first.'
    }
    $values = [ordered]@{}
    foreach ($line in [System.IO.File]::ReadAllLines($Path)) {
        if ($line -match '^\s*([A-Za-z_][A-Za-z0-9_]*)\s*=(.*)$') {
            $key = $Matches[1]
            $value = $Matches[2].Trim()
            if ($value.Length -ge 2 -and
                (($value.StartsWith('"') -and $value.EndsWith('"')) -or
                 ($value.StartsWith("'") -and $value.EndsWith("'")))) {
                $value = $value.Substring(1, $value.Length - 2)
            }
            $values[$key] = $value
        }
    }
    return ,$values
}

function Set-DosthEnvValues {
    param(
        [Parameter(Mandatory = $true)][string]$Path,
        [Parameter(Mandatory = $true)][System.Collections.IDictionary]$Changes
    )
    $lines = [System.Collections.Generic.List[string]]::new()
    $written = @{}
    foreach ($line in [System.IO.File]::ReadAllLines($Path)) {
        if ($line -match '^\s*([A-Za-z_][A-Za-z0-9_]*)\s*=') {
            $key = $Matches[1]
            if ($Changes.Contains($key)) {
                $lines.Add($key + '=' + [string]$Changes[$key])
                $written[$key] = $true
                continue
            }
        }
        $lines.Add($line)
    }
    foreach ($key in $Changes.Keys) {
        if (-not $written.ContainsKey([string]$key)) {
            $lines.Add([string]$key + '=' + [string]$Changes[$key])
        }
    }
    $encoding = [System.Text.UTF8Encoding]::new($false)
    [System.IO.File]::WriteAllLines($Path, $lines, $encoding)
}

function New-DosthBase64Secret {
    $bytes = New-Object byte[] 32
    $generator = [System.Security.Cryptography.RandomNumberGenerator]::Create()
    try {
        $generator.GetBytes($bytes)
        return [Convert]::ToBase64String($bytes)
    } finally {
        $generator.Dispose()
    }
}

function New-DosthHexSecret {
    $bytes = New-Object byte[] 32
    $generator = [System.Security.Cryptography.RandomNumberGenerator]::Create()
    try {
        $generator.GetBytes($bytes)
        return [BitConverter]::ToString($bytes).Replace('-', '').ToLowerInvariant()
    } finally {
        $generator.Dispose()
    }
}

function Test-DosthBase64Secret {
    param([AllowNull()][string]$Value)
    if ([string]::IsNullOrWhiteSpace($Value)) { return $false }
    try {
        return ([Convert]::FromBase64String($Value).Length -eq 32)
    } catch {
        return $false
    }
}

function Assert-DosthEnvSecrets {
    param([Parameter(Mandatory = $true)][System.Collections.IDictionary]$Values)
    foreach ($name in @('DB_PASSWORD', 'RABBITMQ_PASSWORD')) {
        $value = [string]$Values[$name]
        if ([string]::IsNullOrWhiteSpace($value) -or $value -eq 'GENERATED_BY_SETUP_SCRIPT') {
            throw "$name is missing or still a template value. Preserve the existing local secret or create a fresh .env with setup-dev.ps1."
        }
    }
    foreach ($name in @('JWT_SECRET', 'ADMIN_TOTP_ENCRYPTION_KEY')) {
        if (-not (Test-DosthBase64Secret ([string]$Values[$name]))) {
            throw "$name must be a Base64-encoded 32-byte value. Existing .env secrets are never replaced automatically."
        }
    }
}

function Set-DosthComposeEnvironment {
    param([Parameter(Mandatory = $true)][System.Collections.IDictionary]$Values)
    $saved = @{}
    foreach ($name in $Values.Keys) {
        if ($name -in @('GOOGLE_MAPS_ENABLED', 'GOOGLE_MAPS_API_KEY')) { continue }
        $saved[$name] = [Environment]::GetEnvironmentVariable($name, 'Process')
        $value = [string]$Values[$name]
        Set-Item -Path ('Env:' + $name) -Value $value | Out-Null
    }
    return ,$saved
}

function Restore-DosthProcessEnvironment {
    param([Parameter(Mandatory = $true)][System.Collections.IDictionary]$SavedValues)
    foreach ($name in $SavedValues.Keys) {
        if ($null -eq $SavedValues[$name]) {
            Remove-Item -Path ('Env:' + $name) -ErrorAction SilentlyContinue
        } else {
            Set-Item -Path ('Env:' + $name) -Value ([string]$SavedValues[$name]) | Out-Null
        }
    }
}

function Resolve-DosthMapsEnvironment {
    param(
        [Parameter(Mandatory = $true)][System.Collections.IDictionary]$Values,
        [switch]$SkipMaps,
        [switch]$ForcePrompt,
        [switch]$PersistMapsKey
    )
    if ($SkipMaps -and ($PersistMapsKey -or $ForcePrompt)) {
        throw 'Maps cannot be disabled while prompting for or persisting a key.'
    }

    $processEnabled = [Environment]::GetEnvironmentVariable('GOOGLE_MAPS_ENABLED', 'Process')
    $processKey = [Environment]::GetEnvironmentVariable('GOOGLE_MAPS_API_KEY', 'Process')
    $fileEnabled = [string]$Values['GOOGLE_MAPS_ENABLED']
    $fileKey = [string]$Values['GOOGLE_MAPS_API_KEY']

    if ($ForcePrompt) {
        $enabled = $true
        $key = ''
        $source = 'terminal prompt'
    } elseif ($processEnabled -and $processEnabled.ToLowerInvariant() -notin @('true', 'false')) {
        throw 'GOOGLE_MAPS_ENABLED must be true or false.'
    } elseif ($processEnabled) {
        $enabled = $processEnabled.ToLowerInvariant() -eq 'true'
        $source = 'terminal environment'
    } elseif ($fileEnabled -and $fileEnabled.ToLowerInvariant() -notin @('true', 'false')) {
        throw 'GOOGLE_MAPS_ENABLED in .env must be true or false.'
    } elseif ($fileEnabled) {
        $enabled = $fileEnabled.ToLowerInvariant() -eq 'true'
        $source = '.env'
    } else {
        $enabled = -not [string]::IsNullOrWhiteSpace($processKey) -or
            (-not [string]::IsNullOrWhiteSpace($fileKey) -and $fileKey -ne 'YOUR_OWN_GOOGLE_MAPS_API_KEY')
        $source = 'inferred from configured key'
    }

    if ($SkipMaps) {
        $enabled = $false
        $key = ''
        $source = 'disabled for this terminal session'
    } elseif ($enabled) {
        if (-not $ForcePrompt -and
            -not [string]::IsNullOrWhiteSpace($processKey) -and
            $processKey -ne 'YOUR_OWN_GOOGLE_MAPS_API_KEY') {
            $key = $processKey
            $source = 'terminal environment'
        } elseif (-not $ForcePrompt -and
                  -not [string]::IsNullOrWhiteSpace($fileKey) -and
                  $fileKey -ne 'YOUR_OWN_GOOGLE_MAPS_API_KEY') {
            $key = $fileKey
            if (-not $processEnabled) { $source = '.env' }
        } else {
            $secureKey = Read-Host 'Enter your Google Maps server API key (input is hidden)' -AsSecureString
            $pointer = [IntPtr]::Zero
            try {
                $pointer = [Runtime.InteropServices.Marshal]::SecureStringToBSTR($secureKey)
                $key = [Runtime.InteropServices.Marshal]::PtrToStringBSTR($pointer)
            } finally {
                if ($pointer -ne [IntPtr]::Zero) {
                    [Runtime.InteropServices.Marshal]::ZeroFreeBSTR($pointer)
                }
            }
            if ([string]::IsNullOrWhiteSpace($key)) {
                throw 'Maps is enabled but no key was entered. Run with -SkipMaps to use the PostGIS fallback.'
            }
            $source = 'terminal prompt'
        }
        if ($key -notmatch '^[A-Za-z0-9_-]+$') {
            throw 'The Google Maps key format is invalid. The key contents were not displayed.'
        }
    } else {
        if ($PersistMapsKey) {
            throw 'Enable Maps before opting to persist its key.'
        }
        $key = ''
    }

    $enabledValue = if ($enabled) { 'true' } else { 'false' }
    Set-Item -Path Env:GOOGLE_MAPS_ENABLED -Value $enabledValue | Out-Null
    Set-Item -Path Env:GOOGLE_MAPS_API_KEY -Value $key | Out-Null
    if ($PersistMapsKey) {
        Set-DosthEnvValues -Path (Join-Path $script:DosthDevRoot '.env') -Changes ([ordered]@{
            GOOGLE_MAPS_ENABLED = 'true'
            GOOGLE_MAPS_API_KEY = $key
        })
    }
    return [pscustomobject]@{ Enabled = $enabled; Source = $source }
}

function Get-DosthDevProjectName {
    $envPath = Join-Path $script:DosthDevRoot '.env'
    if (Test-Path -LiteralPath $envPath -PathType Leaf) {
        $values = Read-DosthEnvFile -Path $envPath
        $configured = [string]$values['COMPOSE_PROJECT_NAME']
        if (-not [string]::IsNullOrWhiteSpace($configured)) {
            if ($configured -notmatch '^dosth-[a-z0-9_-]+$') {
                throw 'COMPOSE_PROJECT_NAME must begin with dosth- and use lowercase letters, digits, underscores, or hyphens.'
            }
            return $configured
        }
    }
    return 'dosth-backend-team'
}

function Invoke-DosthDockerRead {
    param([Parameter(Mandatory = $true)][string[]]$Arguments)
    # Windows PowerShell can turn native stderr into terminating errors under Stop.
    # Keep stderr private and check the native exit code after fully draining stdout.
    $ErrorActionPreference = 'Continue'
    $PSNativeCommandUseErrorActionPreference = $false
    try {
        $command = Get-Command docker -ErrorAction Stop
        $output = @(& $command @Arguments 2>$null)
        # Native commands update the global automatic variable; a caller may have
        # an unrelated local LASTEXITCODE that would otherwise mask the result.
        $exitCode = $global:LASTEXITCODE
    } catch {
        throw 'Docker inspection failed. Diagnostic output was suppressed to protect credentials.'
    }
    if ($exitCode -ne 0) {
        throw 'Docker inspection failed. Diagnostic output was suppressed to protect credentials.'
    }
    return $output
}

function Get-DosthInspectedContainer {
    param(
        [Parameter(Mandatory = $true)][string]$ContainerId,
        [Parameter(Mandatory = $true)][string]$ProjectName,
        [Parameter(Mandatory = $true)][string[]]$ServiceNames
    )
    if ($ProjectName -cnotmatch '^dosth-[a-z0-9_-]+$' -or $ContainerId -cnotmatch '^[a-f0-9]{64}$') {
        throw 'Container identity or Compose project could not be verified. Nothing was changed.'
    }
    $raw = @(Invoke-DosthDockerRead -Arguments @('inspect', '--type', 'container', $ContainerId))
    try {
        $containers = @(ConvertFrom-Json -InputObject ($raw -join "`n") -ErrorAction Stop)
    } catch {
        throw 'Docker inspection returned invalid JSON. Credential values were not displayed.'
    }
    if ($containers.Count -ne 1 -or $containers[0].Id -cne $ContainerId -or
        $containers[0].Config.Labels.'com.docker.compose.project' -cne $ProjectName -or
        $ServiceNames -cnotcontains $containers[0].Config.Labels.'com.docker.compose.service' -or
        $containers[0].Config.Labels.'com.docker.compose.oneoff' -eq 'true') {
        throw 'Container Compose ownership could not be verified. Nothing was changed.'
    }
    return $containers[0]
}

function Get-DosthComposeContainer {
    param(
        [Parameter(Mandatory = $true)][string]$ProjectName,
        [Parameter(Mandatory = $true)][string]$ServiceName
    )
    if ($ProjectName -cnotmatch '^dosth-[a-z0-9_-]+$') {
        throw 'Credential recovery requires an explicit DOSTH Compose project.'
    }
    $projectFilter = 'label=com.docker.compose.project=' + $ProjectName
    $serviceFilter = 'label=com.docker.compose.service=' + $ServiceName
    # Do not pipe a native command into Select-Object -First: it can terminate Docker
    # early and set LASTEXITCODE to -1 even after a valid container ID was received.
    $containerIds = @(Invoke-DosthDockerRead -Arguments @(
        'ps', '--all', '--no-trunc', '--filter', $projectFilter,
        '--filter', $serviceFilter, '--format', '{{.ID}}'
    ))
    if ($containerIds.Count -eq 0) { return $null }
    if ($containerIds.Count -ne 1 -or [string]$containerIds[0] -cnotmatch '^[a-f0-9]{64}$') {
        throw 'Credential recovery found ambiguous container candidates. Nothing was changed.'
    }
    return Get-DosthInspectedContainer -ContainerId ([string]$containerIds[0]) -ProjectName $ProjectName -ServiceNames @($ServiceName)
}

function Get-DosthInspectedEnvValue {
    param(
        [Parameter(Mandatory = $true)]$Container,
        [Parameter(Mandatory = $true)][string]$VariableName
    )
    if ($null -ne $Container.Config.Env -and $Container.Config.Env -isnot [array]) {
        throw 'Docker inspection returned an invalid environment. Credential values were not displayed.'
    }
    $prefix = $VariableName + '='
    $found = $false
    $value = $null
    foreach ($line in $Container.Config.Env) {
        if ($line -isnot [string]) {
            throw 'Docker inspection returned an invalid environment. Credential values were not displayed.'
        }
        if ($line.StartsWith($prefix, [StringComparison]::Ordinal)) {
            if ($found) { throw 'Duplicate credential environment entries are ambiguous. Nothing was changed.' }
            $value = $line.Substring($prefix.Length)
            $found = $true
        }
    }
    return $value
}

function Get-DosthContainerEnvValue {
    param(
        [Parameter(Mandatory = $true)][string]$ProjectName,
        [Parameter(Mandatory = $true)][string]$ServiceName,
        [Parameter(Mandatory = $true)][string]$VariableName
    )
    $container = Get-DosthComposeContainer -ProjectName $ProjectName -ServiceName $ServiceName
    if ($null -eq $container) { return $null }
    return Get-DosthInspectedEnvValue -Container $container -VariableName $VariableName
}

function Get-DosthApiEnvironmentStatus {
    param([Parameter(Mandatory = $true)]$Container)
    $enabled = Get-DosthInspectedEnvValue -Container $Container -VariableName 'GOOGLE_MAPS_ENABLED'
    $key = Get-DosthInspectedEnvValue -Container $Container -VariableName 'GOOGLE_MAPS_API_KEY'
    if ($enabled -ceq 'true' -and -not [string]::IsNullOrWhiteSpace($key) -and $key -cne 'YOUR_OWN_GOOGLE_MAPS_API_KEY') {
        $mapsState = 'enabled'
    } elseif ($enabled -ceq 'false') {
        $mapsState = 'disabled'
    } else {
        throw 'Maps configuration in the API container is invalid or enabled without an injected key.'
    }
    foreach ($name in @('HELPER_WORKFLOWS_ENABLED', 'HELPER_WORKFLOWS_FANOUT_ENABLED', 'HELPER_WORKFLOWS_LIFECYCLE_ENABLED')) {
        if ((Get-DosthInspectedEnvValue -Container $Container -VariableName $name) -cne 'true') {
            throw 'Dispatch, fanout, and lifecycle flags are not all enabled inside the API container.'
        }
    }
    return $mapsState
}

function Get-DosthHostListenerPorts {
    return @([System.Net.NetworkInformation.IPGlobalProperties]::GetIPGlobalProperties().GetActiveTcpListeners() |
        ForEach-Object { $_.Port })
}

function Assert-DosthCredentialVolume {
    param($Container, [string]$VolumeName, [string]$Destination)
    if ($null -eq $Container) { return }
    $mounts = @($Container.Mounts | Where-Object {
        $_.Type -ceq 'volume' -and $_.Name -ceq $VolumeName -and $_.Destination -ceq $Destination
    })
    if ($mounts.Count -ne 1) {
        throw 'Credential source is not attached to the expected project volume. Nothing was changed.'
    }
}

function Assert-DosthRabbitMqProvenance {
    param($Api, $Broker)
    if ($null -eq $Api -or $null -eq $Broker) {
        throw 'RabbitMQ credential provenance could not be verified. Restore the original credential manually.'
    }
    $hostName = Get-DosthInspectedEnvValue -Container $Api -VariableName 'RABBITMQ_HOST'
    $userName = Get-DosthInspectedEnvValue -Container $Api -VariableName 'RABBITMQ_USER'
    $brokerUser = Get-DosthInspectedEnvValue -Container $Broker -VariableName 'RABBITMQ_DEFAULT_USER'
    if ([string]::IsNullOrWhiteSpace($hostName) -or [string]::IsNullOrWhiteSpace($userName) -or
        $userName -cne $brokerUser) {
        throw 'RabbitMQ credential provenance could not be verified. Restore the original credential manually.'
    }
    foreach ($network in $Broker.NetworkSettings.Networks.PSObject.Properties) {
        $apiNetwork = $Api.NetworkSettings.Networks.PSObject.Properties[$network.Name]
        if ($null -ne $apiNetwork -and -not [string]::IsNullOrWhiteSpace($network.Value.NetworkID) -and
            $apiNetwork.Value.NetworkID -ceq $network.Value.NetworkID -and
            @($network.Value.Aliases) -ccontains $hostName) { return }
    }
    throw 'RabbitMQ credential provenance could not be verified. Restore the original credential manually.'
}

function Get-DosthProjectCredentials {
    param([Parameter(Mandatory = $true)][string]$ProjectName)
    $result = [ordered]@{}
    $api = Get-DosthComposeContainer -ProjectName $ProjectName -ServiceName 'api'
    $db = Get-DosthComposeContainer -ProjectName $ProjectName -ServiceName 'db'
    $broker = Get-DosthComposeContainer -ProjectName $ProjectName -ServiceName 'rabbitmq'
    Assert-DosthCredentialVolume -Container $db -VolumeName ($ProjectName + '_postgres_data') -Destination '/var/lib/postgresql/data'
    Assert-DosthCredentialVolume -Container $broker -VolumeName ($ProjectName + '_rabbitmq_data') -Destination '/var/lib/rabbitmq'
    if ($null -ne $db) {
        $result['DB_PASSWORD'] = Get-DosthInspectedEnvValue -Container $db -VariableName 'POSTGRES_PASSWORD'
    }
    if ($null -ne $broker) {
        $result['RABBITMQ_PASSWORD'] = Get-DosthInspectedEnvValue -Container $broker -VariableName 'RABBITMQ_DEFAULT_PASS'
    }
    if ($null -ne $api) {
        $apiDbPassword = Get-DosthInspectedEnvValue -Container $api -VariableName 'DB_PASSWORD'
        if ($null -ne $apiDbPassword -and $null -ne $result['DB_PASSWORD'] -and
            $apiDbPassword -cne $result['DB_PASSWORD']) {
            throw 'Conflicting PostgreSQL credentials were found. Nothing was changed.'
        }
        $apiBrokerPassword = Get-DosthInspectedEnvValue -Container $api -VariableName 'RABBITMQ_PASSWORD'
        if ($null -ne $apiBrokerPassword) {
            Assert-DosthRabbitMqProvenance -Api $api -Broker $broker
            if ($null -ne $result['RABBITMQ_PASSWORD'] -and $apiBrokerPassword -cne $result['RABBITMQ_PASSWORD']) {
                throw 'Conflicting RabbitMQ credentials were found. Nothing was changed.'
            }
            # Legacy brokers may omit DEFAULT_PASS. Use only this verified API's value.
            $result['RABBITMQ_PASSWORD'] = $apiBrokerPassword
        }
        foreach ($name in @('JWT_SECRET', 'ADMIN_TOTP_ENCRYPTION_KEY')) {
            $result[$name] = Get-DosthInspectedEnvValue -Container $api -VariableName $name
        }
    }
    return ,$result
}

function Assert-DosthDocker {
    if (-not (Get-Command docker -ErrorAction SilentlyContinue)) {
        throw 'Docker Desktop and the Docker CLI are required.'
    }
    $null = & docker compose version 2>&1
    if ($LASTEXITCODE -ne 0) { throw 'Docker Compose V2 is unavailable. Update Docker Desktop.' }
    $null = & docker info --format '{{.ServerVersion}}' 2>&1
    if ($LASTEXITCODE -ne 0) { throw 'Docker Desktop is not running or the current user cannot access its engine.' }
}

function Get-DosthLanIPv4Addresses {
    $addresses = [System.Collections.Generic.List[string]]::new()
    $virtualPattern = '(?i)(virtual|hyper-v|vmware|virtualbox|wsl|docker|bridge|tap|tunnel|vpn)'
    foreach ($adapter in [System.Net.NetworkInformation.NetworkInterface]::GetAllNetworkInterfaces()) {
        if ($adapter.OperationalStatus -ne [System.Net.NetworkInformation.OperationalStatus]::Up) { continue }
        if ($adapter.NetworkInterfaceType -notin @(
            [System.Net.NetworkInformation.NetworkInterfaceType]::Ethernet,
            [System.Net.NetworkInformation.NetworkInterfaceType]::Wireless80211
        )) { continue }
        if ($adapter.Name -match $virtualPattern -or $adapter.Description -match $virtualPattern) { continue }
        foreach ($unicast in $adapter.GetIPProperties().UnicastAddresses) {
            $address = $unicast.Address
            if ($address.AddressFamily -ne [System.Net.Sockets.AddressFamily]::InterNetwork) { continue }
            if ([System.Net.IPAddress]::IsLoopback($address)) { continue }
            $octets = $address.GetAddressBytes()
            if ($octets[0] -eq 169 -and $octets[1] -eq 254) { continue }
            $addresses.Add($address.ToString())
        }
    }
    return ,@($addresses | Sort-Object -Unique)
}

function Resolve-DosthLanIPv4Address {
    param([string]$RequestedAddress)
    $addresses = @(Get-DosthLanIPv4Addresses)
    if ($RequestedAddress) {
        if ($addresses -notcontains $RequestedAddress) {
            throw 'The selected LAN address is not assigned to an active Wi-Fi or Ethernet adapter.'
        }
        return $RequestedAddress
    }
    if ($addresses.Count -eq 0) {
        throw 'No active Wi-Fi or Ethernet IPv4 address is available for LAN access.'
    }
    if ($addresses.Count -eq 1) { return $addresses[0] }
    Write-Host 'Choose the active Wi-Fi or Ethernet IPv4 address for Android testing:'
    for ($index = 0; $index -lt $addresses.Count; $index++) {
        Write-Host ('[{0}] {1}' -f ($index + 1), $addresses[$index])
    }
    $selection = Read-Host 'Enter a number'
    $number = 0
    if (-not [int]::TryParse($selection, [ref]$number) -or
        $number -lt 1 -or $number -gt $addresses.Count) {
        throw 'No valid LAN address was selected.'
    }
    return $addresses[$number - 1]
}
