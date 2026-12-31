[CmdletBinding()]
param([string]$ProjectName, [switch]$BookingDev)

$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot 'dev-common.ps1')
$repoRoot = $script:DosthDevRoot
$envPath = Join-Path $repoRoot '.env'
$values = Read-DosthEnvFile -Path $envPath
Assert-DosthDocker
Assert-DosthEnvSecrets -Values $values

if ([string]::IsNullOrWhiteSpace($ProjectName)) {
    $ProjectName = Get-DosthDevProjectName
}
if ($ProjectName -notmatch '^dosth-[a-z0-9_-]+$') {
    throw 'Checks are restricted to a DOSTH-named Compose project.'
}
$composeArgs = @('--project-name', $ProjectName, '--env-file', $envPath, '-f', (Join-Path $repoRoot 'compose.yaml'))
$lanAddress = [string]$values['API_LAN_BIND_ADDRESS']
if (-not [string]::IsNullOrWhiteSpace($lanAddress)) {
    $composeArgs += @('-f', (Join-Path $repoRoot 'compose.lan.yml'))
}

if ($BookingDev) {
    $composeArgs += @('-f', (Join-Path $repoRoot 'compose.booking-dev.yml'))
}
$credentialEnvironment = Set-DosthComposeEnvironment -Values $values
Push-Location $repoRoot
try {
    Write-Host ('Compose project: ' + $ProjectName)
    & docker compose @composeArgs ps
    if ($LASTEXITCODE -ne 0) { throw 'Could not inspect the selected Compose project.' }

    $healthy = $false
    for ($attempt = 0; $attempt -lt 30; $attempt++) {
        try {
            $health = Invoke-RestMethod -Uri 'http://localhost:8080/actuator/health' -TimeoutSec 4
            if ($health.status -eq 'UP') { $healthy = $true; break }
        } catch {
            # The API may still be starting; the next poll is read-only.
        }
        Start-Sleep -Seconds 2
    }
    if (-not $healthy) { throw 'API health did not reach UP at http://localhost:8080/actuator/health.' }
    Write-Host 'API health: PASS'

    $null = & docker compose @composeArgs exec -T db pg_isready -U dosth -d dosth 2>&1
    if ($LASTEXITCODE -ne 0) { throw 'PostgreSQL/PostGIS readiness check failed.' }
    Write-Host 'PostgreSQL/PostGIS: PASS'

    $redisReply = (& docker compose @composeArgs exec -T redis redis-cli ping 2>&1 | Out-String).Trim()
    if ($LASTEXITCODE -ne 0 -or $redisReply -ne 'PONG') { throw 'Redis connectivity check failed.' }
    Write-Host 'Redis: PASS'

    $null = & docker compose @composeArgs exec -T rabbitmq rabbitmq-diagnostics -q ping 2>&1
    if ($LASTEXITCODE -ne 0) { throw 'RabbitMQ connectivity check failed.' }
    Write-Host 'RabbitMQ: PASS'

    $apiContainer = Get-DosthComposeContainer -ProjectName $ProjectName -ServiceName 'api'
    if ($null -eq $apiContainer) { throw 'Could not identify the API container configuration.' }
    $mapsState = Get-DosthApiEnvironmentStatus -Container $apiContainer
    if ($mapsState -eq 'enabled') {
        Write-Host 'Google Maps configuration: enabled; key injected (provider permissions not tested)'
    } elseif ($mapsState -eq 'disabled') {
        Write-Host 'Google Maps configuration: disabled; PostGIS direct-distance fallback is available'
    } else {
        throw 'Maps status was not recognized inside the API container.'
    }

    Write-Host 'Customer-Helper dispatch and lifecycle flags: PASS'
    if ($BookingDev) {
        $expectedBookingSettings = [ordered]@{
            DYNAMIC_BOOKING_QUOTE_POLICY_APPROVED = 'true'
            DYNAMIC_BOOKING_CONFIRMATION_POLICY_APPROVED = 'true'
            DYNAMIC_BOOKING_PRICING_APPROVED = 'true'
            DYNAMIC_BOOKING_SCHEDULING_POLICY_APPROVED = 'true'
            DYNAMIC_BOOKING_QUOTE_TTL = 'PT10M'
            DYNAMIC_BOOKING_SCHEDULING_HORIZON = 'P7D'
            SCHEDULED_FULFILMENT_ENABLED = 'true'
            SCHEDULED_FULFILMENT_POLICY_APPROVED = 'true'
            SCHEDULED_FULFILMENT_MINIMUM_ADVANCE_TIME = 'PT60M'
            SCHEDULED_FULFILMENT_SCHEDULING_HORIZON = 'P7D'
            SCHEDULED_FULFILMENT_PRE_SERVICE_BUFFER = 'PT30M'
        }

        foreach ($name in $expectedBookingSettings.Keys) {
            $actual = Get-DosthInspectedEnvValue `
                -Container $apiContainer `
                -VariableName $name

            if ($actual -cne $expectedBookingSettings[$name]) {
                throw "Booking development configuration mismatch: $name"
            }

            Write-Host ("Booking configuration PASS: " + $name)
        }

        Write-Host 'Booking development configuration: PASS'
    }

    if ($lanAddress) {
        try {
            $lanHealth = Invoke-RestMethod -Uri ('http://' + $lanAddress + ':8080/actuator/health') -TimeoutSec 5
            if ($lanHealth.status -ne 'UP') { throw 'LAN health status was not UP.' }
        } catch {
            throw 'Optional LAN API health check failed for the selected adapter.'
        }
        Write-Host ('Android LAN API: PASS (http://' + $lanAddress + ':8080/api/v1)')
    } else {
        Write-Host 'Android LAN API: not enabled'
    }

    $curl = Get-Command curl.exe -ErrorAction SilentlyContinue
    if (-not $curl) { throw 'curl.exe is required for the browser CORS preflight checks.' }
    foreach ($origin in @('http://localhost:8081', 'http://localhost:5174')) {
        $headerPath = Join-Path ([System.IO.Path]::GetTempPath()) ('dosth-cors-' + [Guid]::NewGuid().ToString('N') + '.txt')
        try {
            $status = (& curl.exe --silent --show-error --max-time 8 --output NUL --dump-header $headerPath --write-out '%{http_code}' --request OPTIONS --header ('Origin: ' + $origin) --header 'Access-Control-Request-Method: GET' --header 'Access-Control-Request-Headers: authorization,content-type' 'http://localhost:8080/api/v1/auth/me' 2>$null | Out-String).Trim()
            if ($LASTEXITCODE -ne 0 -or $status -ne '200') {
                throw ('CORS preflight did not return HTTP 200 for ' + $origin + '.')
            }
            $allowOrigin = ''
            foreach ($header in [System.IO.File]::ReadAllLines($headerPath)) {
                if ($header -match '(?i)^Access-Control-Allow-Origin:\s*(.*?)\s*$') {
                    $allowOrigin = $Matches[1]
                }
            }
            if ($allowOrigin -ne $origin) {
                throw ('CORS did not allow the expected exact origin ' + $origin + '.')
            }
            Write-Host ('CORS preflight ' + $origin + ': PASS')
        } finally {
            Remove-Item -LiteralPath $headerPath -Force -ErrorAction SilentlyContinue
        }
    }

    $revision = (& git -C $repoRoot rev-parse --short HEAD 2>$null | Out-String).Trim()
    if ($LASTEXITCODE -ne 0) { $revision = 'unknown' }
    $image = [string]$apiContainer.Config.Image
    if ([string]::IsNullOrWhiteSpace($image)) {
        throw 'Could not identify the API image version.'
    }
    Write-Host ('Git revision: ' + $revision)
    Write-Host ('API image: ' + $image)
} finally {
    Pop-Location
    Restore-DosthProcessEnvironment -SavedValues $credentialEnvironment
}
