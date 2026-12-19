[CmdletBinding()]
param([string]$ProjectName)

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

    $mapsCheck = 'if [ "$GOOGLE_MAPS_ENABLED" = "true" ]; then test -n "$GOOGLE_MAPS_API_KEY" && test "$GOOGLE_MAPS_API_KEY" != "YOUR_OWN_GOOGLE_MAPS_API_KEY" && printf enabled; elif [ "$GOOGLE_MAPS_ENABLED" = "false" ]; then printf disabled; else exit 3; fi'
    $mapsState = (& docker compose @composeArgs exec -T api sh -c $mapsCheck 2>$null | Out-String).Trim()
    if ($LASTEXITCODE -ne 0) { throw 'Maps configuration in the API container is invalid or enabled without an injected key.' }
    if ($mapsState -eq 'enabled') {
        Write-Host 'Google Maps configuration: enabled; key injected (provider permissions not tested)'
    } elseif ($mapsState -eq 'disabled') {
        Write-Host 'Google Maps configuration: disabled; PostGIS direct-distance fallback is available'
    } else {
        throw 'Maps status was not recognized inside the API container.'
    }

    $workflowCheck = 'test "$HELPER_WORKFLOWS_ENABLED" = "true" && test "$HELPER_WORKFLOWS_FANOUT_ENABLED" = "true" && test "$HELPER_WORKFLOWS_LIFECYCLE_ENABLED" = "true"'
    $null = & docker compose @composeArgs exec -T api sh -c $workflowCheck 2>&1
    if ($LASTEXITCODE -ne 0) { throw 'Dispatch, fanout, and lifecycle flags are not all enabled inside the API container.' }
    Write-Host 'Customer-Helper dispatch and lifecycle flags: PASS'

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
    $apiContainer = (& docker compose @composeArgs ps --quiet api 2>$null | Out-String).Trim()
    if ($LASTEXITCODE -ne 0 -or [string]::IsNullOrWhiteSpace($apiContainer)) {
        throw 'Could not identify the API container image.'
    }
    $image = (& docker inspect --format '{{.Config.Image}}' $apiContainer 2>$null | Out-String).Trim()
    if ($LASTEXITCODE -ne 0 -or [string]::IsNullOrWhiteSpace($image)) {
        throw 'Could not identify the API image version.'
    }
    Write-Host ('Git revision: ' + $revision)
    Write-Host ('API image: ' + $image)
} finally {
    Pop-Location
    Restore-DosthProcessEnvironment -SavedValues $credentialEnvironment
}
