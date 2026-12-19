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

function Get-DosthContainerEnvValue {
    param(
        [Parameter(Mandatory = $true)][string]$ProjectName,
        [Parameter(Mandatory = $true)][string]$ServiceName,
        [Parameter(Mandatory = $true)][string]$VariableName
    )
    $projectFilter = 'label=com.docker.compose.project=' + $ProjectName
    $serviceFilter = 'label=com.docker.compose.service=' + $ServiceName
    $containerId = (& docker ps --all --filter $projectFilter --filter $serviceFilter --format '{{.ID}}' 2>$null | Select-Object -First 1)
    if ($LASTEXITCODE -ne 0 -or [string]::IsNullOrWhiteSpace([string]$containerId)) { return $null }
    $lines = @(& docker inspect --format '{{range .Config.Env}}{{println .}}{{end}}' ([string]$containerId) 2>$null)
    if ($LASTEXITCODE -ne 0) { return $null }
    $prefix = $VariableName + '='
    foreach ($line in $lines) {
        if ([string]$line -like ($prefix + '*')) {
            return ([string]$line).Substring($prefix.Length)
        }
    }
    return $null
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
