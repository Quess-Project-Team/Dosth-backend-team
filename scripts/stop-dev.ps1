[CmdletBinding()]
param(
    [Parameter(Mandatory = $true)]
    [ValidatePattern('^dosth-[a-z0-9_-]+$')]
    [string]$ProjectName
)

$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot 'dev-common.ps1')
Assert-DosthDocker

$label = 'label=com.docker.compose.project=' + $ProjectName
$devLabel = 'label=com.dosth.local-dev=true'
$containerIds = @(& docker ps --filter $label --filter $devLabel --format '{{.ID}}')
if ($LASTEXITCODE -ne 0) { throw 'Could not inspect the selected Docker Compose project.' }
$containerIds = @($containerIds | Where-Object { -not [string]::IsNullOrWhiteSpace([string]$_) })
if ($containerIds.Count -eq 0) {
    Write-Host ('No running containers belong to ' + $ProjectName + '.')
    Write-Host 'Persistent volumes and credentials were left untouched.'
    return
}

$names = @(& docker ps --filter $label --filter $devLabel --format '{{.Names}}')
Write-Host ('Selected project: ' + $ProjectName)
Write-Host ('Containers to stop: ' + ($names -join ', '))
$confirmation = Read-Host ('Type ' + $ProjectName + ' to stop only this project; its volumes will be preserved')
if ($confirmation -cne $ProjectName) {
    Write-Host 'Stopped nothing.'
    return
}

& docker stop --time 20 @containerIds
if ($LASTEXITCODE -ne 0) { throw 'One or more selected project containers could not be stopped.' }
Write-Host 'Selected development containers stopped. Named volumes and .env were preserved.'
