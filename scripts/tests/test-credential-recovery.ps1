[CmdletBinding()]
param(
    [string]$SourceRoot,
    [switch]$ProbeOnly,
    [ValidateSet('All', 'Credentials', 'Startup')][string]$Suite = 'All'
)

$ErrorActionPreference = 'Stop'
$ProgressPreference = 'SilentlyContinue'
if ([string]::IsNullOrWhiteSpace($SourceRoot)) {
    $SourceRoot = Split-Path -Parent (Split-Path -Parent $PSScriptRoot)
}
$nativeShell = (Get-Process -Id $PID).Path
$testRoot = Join-Path ([IO.Path]::GetTempPath()) ('dosth-credential-tests-' + [Guid]::NewGuid().ToString('N'))
$repo = Join-Path $testRoot 'repo'
$statePath = Join-Path $testRoot 'docker-state.json'
$callPath = Join-Path $testRoot 'docker-calls.jsonl'
$fixturePath = Join-Path $PSScriptRoot 'fixtures/docker.ps1'
$savedEnvironment = @{}
$testVariables = @('DOSTH_TEST_NATIVE_SHELL', 'DOSTH_TEST_DOCKER_FIXTURE', 'DOSTH_TEST_DOCKER_STATE',
    'DOSTH_TEST_DOCKER_CALLS', 'GOOGLE_MAPS_ENABLED', 'GOOGLE_MAPS_API_KEY', 'DB_PASSWORD',
    'RABBITMQ_PASSWORD', 'JWT_SECRET', 'ADMIN_TOTP_ENCRYPTION_KEY', 'BACKEND_IMAGE_TAG')
$previousAlias = Get-Alias docker -ErrorAction SilentlyContinue
$previousGitAlias = Get-Alias git -ErrorAction SilentlyContinue
$script:passed = 0
$script:failed = [System.Collections.Generic.List[string]]::new()
$script:dbSecret = 'fixture-db-secret'
$script:brokerSecret = 'fixture-broker-secret'
$script:jwtSecret = [Convert]::ToBase64String([Text.Encoding]::UTF8.GetBytes(('j' * 32)))
$script:totpSecret = [Convert]::ToBase64String([Text.Encoding]::UTF8.GetBytes(('t' * 32)))
$script:diagnosticSecret = 'fixture-sensitive-diagnostic-must-not-appear'
$envPath = Join-Path $repo '.env'

function Assert-Test {
    param([bool]$Condition)
    if (-not $Condition) { throw 'Fixture assertion failed.' }
}

function Invoke-Test {
    param([string]$Name, [scriptblock]$Body, [string]$Group = 'Credentials')
    if ($Suite -ne 'All' -and $Suite -ne $Group) { return }
    try {
        Reset-Fixture
        & $Body
        $script:passed++
        Write-Host ('PASS ' + $Name)
    } catch {
        $script:failed.Add($Name)
        # Never print exceptions: a parser/native error could contain a secret.
        Write-Host ('FAIL ' + $Name)
    }
}

function New-FixtureContainer {
    param([string]$Service, [string]$IdCharacter, [string[]]$Entries)
    $mounts = @()
    if ($Service -eq 'db') {
        $mounts = @([pscustomobject]@{ Type='volume'; Name='dosth-fixture_postgres_data'; Destination='/var/lib/postgresql/data' })
    } elseif ($Service -eq 'rabbitmq') {
        $mounts = @([pscustomobject]@{ Type='volume'; Name='dosth-fixture_rabbitmq_data'; Destination='/var/lib/rabbitmq' })
    }
    return [pscustomobject]@{
        Id=($IdCharacter * 64)
        State=[pscustomobject]@{ Status='exited' }
        Config=[pscustomobject]@{
            Labels=[pscustomobject]@{ 'com.docker.compose.project'='dosth-fixture'; 'com.docker.compose.service'=$Service }
            Env=@($Entries)
        }
        Mounts=$mounts
        NetworkSettings=[pscustomobject]@{ Networks=[pscustomobject]@{
            'dosth-fixture_default'=[pscustomobject]@{ NetworkID=('d' * 64); Aliases=@($Service) }
        } }
    }
}

function Reset-Fixture {
    $script:state = [pscustomobject]@{
        Containers=@(
            (New-FixtureContainer db a @('POSTGRES_USER=dosth', ('POSTGRES_PASSWORD=' + $script:dbSecret))),
            (New-FixtureContainer rabbitmq b @('RABBITMQ_DEFAULT_USER=dosth', ('RABBITMQ_DEFAULT_PASS=' + $script:brokerSecret))),
            (New-FixtureContainer api c @('RABBITMQ_HOST=rabbitmq', 'RABBITMQ_USER=dosth',
                ('DB_PASSWORD=' + $script:dbSecret), ('RABBITMQ_PASSWORD=' + $script:brokerSecret),
                ('JWT_SECRET=' + $script:jwtSecret), ('ADMIN_TOTP_ENCRYPTION_KEY=' + $script:totpSecret)))
        )
        Volumes=@('dosth-fixture_postgres_data', 'dosth-fixture_rabbitmq_data')
        FailOperation=''; FailureStdout=''; WarnOperation=''; IgnoreFilters=$false
        InvalidJson=$false; InspectIdMismatch=$false; ListDelayMilliseconds=150
        ListenPorts=@(); PortBindings=@()
        DiagnosticSecret=$script:diagnosticSecret
    }
    Copy-Item -LiteralPath (Join-Path $repo '.env.example') -Destination $envPath -Force
    [IO.File]::WriteAllText($envPath, ([IO.File]::ReadAllText($envPath).Replace('dosth-backend-team', 'dosth-fixture')))
    [IO.File]::WriteAllText($callPath, '')
    Save-Fixture
}

function Save-Fixture {
    [IO.File]::WriteAllText($statePath, (ConvertTo-Json -InputObject $script:state -Depth 15), [Text.UTF8Encoding]::new($false))
}

function Set-FixtureEntry {
    param([int]$Index, [string]$Name, [AllowNull()][string]$Value, [switch]$Remove)
    $prefix = $Name + '='
    $entries = @($script:state.Containers[$Index].Config.Env | Where-Object {
        -not ([string]$_).StartsWith($prefix, [StringComparison]::Ordinal)
    })
    if (-not $Remove) { $entries += ($prefix + $Value) }
    $script:state.Containers[$Index].Config.Env = $entries
    Save-Fixture
}

function Invoke-FixtureSetup {
    $records = [System.Collections.Generic.List[object]]::new()
    $success = $true
    try {
        & (Join-Path $repo 'scripts/setup-dev.ps1') -SkipMaps *>&1 | ForEach-Object { $records.Add($_) }
    } catch {
        $success = $false
        $records.Add($_)
    }
    return [pscustomobject]@{ Success=$success; Transcript=($records | Out-String) }
}

function Assert-NoSecretOutput {
    param([string]$Transcript)
    foreach ($secret in @($script:dbSecret, $script:brokerSecret, $script:jwtSecret, $script:totpSecret, $script:diagnosticSecret)) {
        Assert-Test (-not $Transcript.Contains($secret))
    }
}

function Assert-SetupFailsUnchanged {
    $before = [IO.File]::ReadAllText($envPath)
    $result = Invoke-FixtureSetup
    Assert-Test (-not $result.Success)
    Assert-Test ([IO.File]::ReadAllText($envPath) -ceq $before)
    Assert-NoSecretOutput $result.Transcript
}

function Assert-RecoveryFails {
    param([scriptblock]$Action)
    $caught = $false
    try { $null = & $Action } catch {
        $caught = $true
        Assert-NoSecretOutput ([string]$_)
    }
    Assert-Test $caught
}

function Prepare-StartupFixture {
    $script:state.Containers += New-FixtureContainer redis e @()
    foreach ($container in $script:state.Containers) {
        $container.Config.Labels | Add-Member -NotePropertyName 'com.dosth.local-dev' -NotePropertyValue 'true' -Force
    }
    Set-DosthEnvValues $envPath ([ordered]@{
        DB_PASSWORD=$script:dbSecret; RABBITMQ_PASSWORD=$script:brokerSecret
        JWT_SECRET=$script:jwtSecret; ADMIN_TOTP_ENCRYPTION_KEY=$script:totpSecret
    })
    $env:BACKEND_IMAGE_TAG='fixture-original-tag'
    Save-Fixture
}

function Invoke-FixtureStart {
    param([switch]$AdoptExistingProject, [switch]$AllowWorkflowRecovery, [switch]$ApiOnly)
    $records = [System.Collections.Generic.List[object]]::new()
    $success = $true
    $startParameters = @{
        SkipMaps=$true; AdoptExistingProject=[bool]$AdoptExistingProject
        AllowWorkflowRecovery=[bool]$AllowWorkflowRecovery; ApiOnly=[bool]$ApiOnly
    }
    $before = [IO.File]::ReadAllText($envPath)
    try {
        & (Join-Path $repo 'scripts/start-dev.ps1') @startParameters *>&1 | ForEach-Object { $records.Add($_) }
    } catch {
        $success = $false
        $records.Add($_)
    }
    $transcript = $records | Out-String
    Assert-NoSecretOutput $transcript
    Assert-Test ([IO.File]::ReadAllText($envPath) -ceq $before)
    Assert-Test ($env:BACKEND_IMAGE_TAG -ceq 'fixture-original-tag')
    Assert-Test ($env:DB_PASSWORD -ceq 'fixture-stale-process-value')
    $calls = @(Get-Content -LiteralPath $callPath | ForEach-Object { ,(ConvertFrom-Json -InputObject $_) })
    $operations = @($calls | Where-Object {
        $_[0] -eq 'compose' -and ($_ -contains 'pull' -or $_ -contains 'build' -or $_ -contains 'up')
    })
    return [pscustomobject]@{ Success=$success; Transcript=$transcript; Calls=$calls; Operations=$operations }
}

function Assert-StartupBlocked {
    param($Result, [string]$Reason)
    Assert-Test (-not $Result.Success)
    Assert-Test ($Result.Operations.Count -eq 0)
    Assert-Test ($Result.Transcript.Contains($Reason))
}

function Assert-StartupBarrier {
    param($Result, [string]$Operation='pull')
    Assert-Test (-not $Result.Success)
    Assert-Test ($Result.Operations.Count -eq 1)
    Assert-Test ($Result.Operations[0] -contains $Operation)
    Assert-Test ($Result.Transcript.Contains('fixture-service-operation-blocked'))
    foreach ($call in @($Result.Calls | Where-Object { $_[0] -eq 'inspect' })) {
        Assert-Test ($call -contains '--type' -and $call -contains 'container' -and $call -notcontains '--format')
    }
}

function New-ApiStatusFixture {
    return New-FixtureContainer api c @('GOOGLE_MAPS_ENABLED=false',
        'HELPER_WORKFLOWS_ENABLED=true', 'HELPER_WORKFLOWS_FANOUT_ENABLED=true', 'HELPER_WORKFLOWS_LIFECYCLE_ENABLED=true')
}

try {
    $null = New-Item -ItemType Directory -Path (Join-Path $repo 'scripts') -Force
    foreach ($name in @('dev-common.ps1', 'setup-dev.ps1', 'start-dev.ps1', 'check-dev.ps1')) {
        Copy-Item -LiteralPath (Join-Path $SourceRoot ('scripts/' + $name)) -Destination (Join-Path $repo 'scripts')
    }
    foreach ($name in @('.env.example', '.gitignore', 'compose.yaml')) {
        Copy-Item -LiteralPath (Join-Path $SourceRoot $name) -Destination $repo
    }
    # Replace only the host listener data source in the copied helper, never real sockets.
    [IO.File]::AppendAllText((Join-Path $repo 'scripts/dev-common.ps1'), @'

function Get-DosthHostListenerPorts {
    $fixture = Get-Content -LiteralPath $env:DOSTH_TEST_DOCKER_STATE -Raw | ConvertFrom-Json
    return @($fixture.ListenPorts)
}
'@)
    foreach ($name in $testVariables) { $savedEnvironment[$name] = [Environment]::GetEnvironmentVariable($name, 'Process') }
    $env:DOSTH_TEST_NATIVE_SHELL = $nativeShell
    $env:DOSTH_TEST_DOCKER_FIXTURE = $fixturePath
    $env:DOSTH_TEST_DOCKER_STATE = $statePath
    $env:DOSTH_TEST_DOCKER_CALLS = $callPath
    $env:GOOGLE_MAPS_ENABLED = 'false'
    $env:GOOGLE_MAPS_API_KEY = ''
    foreach ($name in @('DB_PASSWORD', 'RABBITMQ_PASSWORD', 'JWT_SECRET', 'ADMIN_TOTP_ENCRYPTION_KEY')) {
        [Environment]::SetEnvironmentVariable($name, 'fixture-stale-process-value', 'Process')
    }
    if ($env:OS -eq 'Windows_NT') {
        $shim = Join-Path $testRoot 'docker.cmd'
        [IO.File]::WriteAllText($shim, '@"%DOSTH_TEST_NATIVE_SHELL%" -NoLogo -NoProfile -NonInteractive -ExecutionPolicy Bypass -File "%DOSTH_TEST_DOCKER_FIXTURE%" %*' + "`r`n")
    } else {
        $shim = Join-Path $testRoot 'docker'
        [IO.File]::WriteAllText($shim, "#!/bin/sh`n" + 'exec "$DOSTH_TEST_NATIVE_SHELL" -NoLogo -NoProfile -NonInteractive -File "$DOSTH_TEST_DOCKER_FIXTURE" "$@"' + "`n")
        & chmod +x $shim
        if ($LASTEXITCODE -ne 0) { throw 'Could not prepare native fixture.' }
    }
    Set-Alias -Name docker -Value $shim -Scope Script
    Set-Alias -Name git -Value $shim -Scope Script
    . (Join-Path $repo 'scripts/dev-common.ps1')

    if ($ProbeOnly) {
        Reset-Fixture
        $value = Get-DosthContainerEnvValue -ProjectName dosth-fixture -ServiceName db -VariableName POSTGRES_PASSWORD
        $calls = @(Get-Content -LiteralPath $callPath | ForEach-Object { ,(ConvertFrom-Json -InputObject $_) })
        [pscustomobject]@{ PowerShell=$PSVersionTable.PSVersion.ToString(); RecoverySucceeded=($value -ceq $script:dbSecret); InspectReached=(@($calls | Where-Object { $_[0] -eq 'inspect' }).Count -gt 0) } | ConvertTo-Json -Compress
        return
    }

    Invoke-Test 'stopped container JSON recovery drains native stdout' {
        $value = Get-DosthContainerEnvValue dosth-fixture db POSTGRES_PASSWORD
        Assert-Test ($value -ceq $script:dbSecret)
    }
    Invoke-Test 'running container recovery' {
        $script:state.Containers[2].State.Status = 'running'; Save-Fixture
        Assert-Test ((Get-DosthContainerEnvValue dosth-fixture api JWT_SECRET) -ceq $script:jwtSecret)
    }
    Invoke-Test 'project and service filters include all states and full IDs' {
        $null = Get-DosthContainerEnvValue dosth-fixture db POSTGRES_PASSWORD
        $calls = @(Get-Content -LiteralPath $callPath | ForEach-Object { ,(ConvertFrom-Json -InputObject $_) })
        Assert-Test ($calls[0] -contains '--all' -and $calls[0] -contains '--no-trunc')
        Assert-Test ($calls[0] -contains 'label=com.docker.compose.project=dosth-fixture')
        Assert-Test ($calls[0] -contains 'label=com.docker.compose.service=db')
        Assert-Test ($calls[1] -contains 'container' -and $calls[1] -notcontains '--format')
    }
    Invoke-Test 'foreign project is isolated' {
        Assert-Test ($null -eq (Get-DosthContainerEnvValue dosth-other db POSTGRES_PASSWORD))
    }
    Invoke-Test 'inspection rejects incorrect project labels even if listing lies' {
        $script:state.Containers = @($script:state.Containers[0]); $script:state.IgnoreFilters = $true
        $script:state.Containers[0].Config.Labels.'com.docker.compose.project' = 'dosth-other'; Save-Fixture
        Assert-RecoveryFails { Get-DosthContainerEnvValue dosth-fixture db POSTGRES_PASSWORD }
    }
    Invoke-Test 'inspection rejects incorrect service labels' {
        $script:state.Containers = @($script:state.Containers[0]); $script:state.IgnoreFilters = $true
        $script:state.Containers[0].Config.Labels.'com.docker.compose.service' = 'api'; Save-Fixture
        Assert-RecoveryFails { Get-DosthContainerEnvValue dosth-fixture db POSTGRES_PASSWORD }
    }
    Invoke-Test 'JSON environment parsing uses exact names and preserves equals and literals' {
        $literal = 'fixture=$name # literal=''quote''=tail'
        Set-FixtureEntry 0 POSTGRES_PASSWORD $literal
        $script:state.Containers[0].Config.Env += 'POSTGRES_PASSWORD_EXTRA=wrong'; Save-Fixture
        Assert-Test ((Get-DosthContainerEnvValue dosth-fixture db POSTGRES_PASSWORD) -ceq $literal)
        Assert-Test ($null -eq (Get-DosthContainerEnvValue dosth-fixture db postgres_password))
    }
    Invoke-Test 'missing environment variable returns no credential' {
        Set-FixtureEntry 0 POSTGRES_PASSWORD -Remove
        Assert-Test ($null -eq (Get-DosthContainerEnvValue dosth-fixture db POSTGRES_PASSWORD))
    }
    Invoke-Test 'native list failure rejects plausible stdout and redacts stderr' {
        $script:state.FailOperation='ps'; $script:state.FailureStdout=('a' * 64); Save-Fixture
        Assert-RecoveryFails { Get-DosthContainerEnvValue dosth-fixture db POSTGRES_PASSWORD }
    }
    Invoke-Test 'native inspection failure rejects output and redacts stderr' {
        $script:state.FailOperation='inspect'; $script:state.FailureStdout='[]'; Save-Fixture
        Assert-RecoveryFails { Get-DosthContainerEnvValue dosth-fixture db POSTGRES_PASSWORD }
    }
    Invoke-Test 'caller local exit code cannot mask native success or failure' {
        $LASTEXITCODE=73
        Assert-Test ((Get-DosthContainerEnvValue dosth-fixture db POSTGRES_PASSWORD) -ceq $script:dbSecret)
        $LASTEXITCODE=0
        $script:state.FailOperation='inspect'; Save-Fixture
        Assert-RecoveryFails { Get-DosthContainerEnvValue dosth-fixture db POSTGRES_PASSWORD }
    }
    Invoke-Test 'native error preference is local to recovery' {
        $PSNativeCommandUseErrorActionPreference=$true
        Assert-Test ((Get-DosthContainerEnvValue dosth-fixture db POSTGRES_PASSWORD) -ceq $script:dbSecret)
        $script:state.FailOperation='inspect'; Save-Fixture
        Assert-RecoveryFails { Get-DosthContainerEnvValue dosth-fixture db POSTGRES_PASSWORD }
        Assert-Test $PSNativeCommandUseErrorActionPreference
    }
    Invoke-Test 'native warning stderr with exit zero succeeds under Stop' {
        $script:state.WarnOperation='inspect'; Save-Fixture
        Assert-Test ((Get-DosthContainerEnvValue dosth-fixture db POSTGRES_PASSWORD) -ceq $script:dbSecret)
        Assert-Test ($ErrorActionPreference -eq 'Stop')
    }
    Invoke-Test 'secret redaction covers every output stream' {
        $script:state.WarnOperation='inspect'; Save-Fixture
        $transcript = @(& { $null = Get-DosthContainerEnvValue dosth-fixture db POSTGRES_PASSWORD } *>&1) | Out-String
        Assert-NoSecretOutput $transcript
        Assert-Test ([string]::IsNullOrWhiteSpace($transcript))
    }
    Invoke-Test 'invalid JSON cannot disclose its payload' {
        $script:state.InvalidJson=$true; Save-Fixture
        Assert-RecoveryFails { Get-DosthContainerEnvValue dosth-fixture db POSTGRES_PASSWORD }
    }
    Invoke-Test 'multiple service containers fail safely' {
        $script:state.Containers += New-FixtureContainer db e @(('POSTGRES_PASSWORD=' + $script:dbSecret)); Save-Fixture
        Assert-RecoveryFails { Get-DosthContainerEnvValue dosth-fixture db POSTGRES_PASSWORD }
    }
    Invoke-Test 'duplicate environment entries fail safely' {
        $script:state.Containers[0].Config.Env += 'POSTGRES_PASSWORD=conflicting'; Save-Fixture
        Assert-RecoveryFails { Get-DosthContainerEnvValue dosth-fixture db POSTGRES_PASSWORD }
    }
    Invoke-Test 'inspection identity mismatch fails safely' {
        $script:state.InspectIdMismatch=$true; Save-Fixture
        Assert-RecoveryFails { Get-DosthContainerEnvValue dosth-fixture db POSTGRES_PASSWORD }
    }
    Invoke-Test 'one-off service container is not a recovery source' {
        $script:state.Containers[0].Config.Labels | Add-Member -NotePropertyName 'com.docker.compose.oneoff' -NotePropertyValue 'True'; Save-Fixture
        Assert-RecoveryFails { Get-DosthContainerEnvValue dosth-fixture db POSTGRES_PASSWORD }
    }
    Invoke-Test 'legacy RabbitMQ uses verified API credential without broker DEFAULT_PASS' {
        Set-FixtureEntry 1 RABBITMQ_DEFAULT_PASS -Remove
        $result=Invoke-FixtureSetup; Assert-Test $result.Success
        $values=Read-DosthEnvFile $envPath
        Assert-Test ($values['RABBITMQ_PASSWORD'] -ceq $script:brokerSecret)
        Assert-Test ($values['DB_PASSWORD'] -ceq $script:dbSecret)
        Assert-Test ($values['JWT_SECRET'] -ceq $script:jwtSecret)
        Assert-Test ($values['ADMIN_TOTP_ENCRYPTION_KEY'] -ceq $script:totpSecret)
        Assert-NoSecretOutput $result.Transcript
    }
    Invoke-Test 'legacy fallback rejects a different broker host' {
        Set-FixtureEntry 1 RABBITMQ_DEFAULT_PASS -Remove; Set-FixtureEntry 2 RABBITMQ_HOST 'external-broker'
        Assert-SetupFailsUnchanged
    }
    Invoke-Test 'legacy fallback rejects a different broker username' {
        Set-FixtureEntry 1 RABBITMQ_DEFAULT_PASS -Remove; Set-FixtureEntry 2 RABBITMQ_USER 'other-user'
        Assert-SetupFailsUnchanged
    }
    Invoke-Test 'legacy fallback rejects unknown broker username provenance' {
        Set-FixtureEntry 1 RABBITMQ_DEFAULT_PASS -Remove; Set-FixtureEntry 1 RABBITMQ_DEFAULT_USER -Remove
        Assert-SetupFailsUnchanged
    }
    Invoke-Test 'legacy fallback requires the original broker container' {
        $script:state.Containers=@($script:state.Containers[0], $script:state.Containers[2]); Save-Fixture
        Assert-SetupFailsUnchanged
    }
    Invoke-Test 'legacy fallback requires the same Docker network identity' {
        Set-FixtureEntry 1 RABBITMQ_DEFAULT_PASS -Remove
        $script:state.Containers[2].NetworkSettings.Networks.'dosth-fixture_default'.NetworkID=('e' * 64); Save-Fixture
        Assert-SetupFailsUnchanged
    }
    Invoke-Test 'legacy fallback requires an actual broker network alias' {
        Set-FixtureEntry 1 RABBITMQ_DEFAULT_PASS -Remove
        $script:state.Containers[1].NetworkSettings.Networks.'dosth-fixture_default'.Aliases=@('other-broker'); Save-Fixture
        Assert-SetupFailsUnchanged
    }
    Invoke-Test 'credential source must mount the expected persistent project volume' {
        $script:state.Containers[1].Mounts[0].Name='dosth-other_rabbitmq_data'; Save-Fixture
        Assert-SetupFailsUnchanged
    }
    Invoke-Test 'PostgreSQL API and database credential conflicts fail without writes' {
        Set-FixtureEntry 2 DB_PASSWORD $script:dbSecret.ToUpperInvariant()
        Assert-SetupFailsUnchanged
    }
    Invoke-Test 'RabbitMQ API and broker credential conflicts fail without writes' {
        Set-FixtureEntry 2 RABBITMQ_PASSWORD 'conflicting-broker-password'
        Assert-SetupFailsUnchanged
    }
    Invoke-Test 'existing env values conflicting with recovery are never overwritten' {
        Set-DosthEnvValues $envPath ([ordered]@{ DB_PASSWORD='existing-different-password' })
        Assert-SetupFailsUnchanged
    }
    Invoke-Test 'existing volumes with unavailable credentials never receive replacements' {
        $script:state.Containers=@(); Save-Fixture
        Assert-SetupFailsUnchanged
    }
    Invoke-Test 'each persistent volume type prevents fresh secret generation' {
        foreach ($suffix in @('postgres_data','redis_data','rabbitmq_data')) {
            $script:state.Containers=@(); $script:state.Volumes=@('dosth-fixture_' + $suffix); Save-Fixture
            Assert-SetupFailsUnchanged
        }
    }
    Invoke-Test 'invalid recovered keys are rejected before any env writes' {
        Set-FixtureEntry 2 JWT_SECRET 'invalid-base64'
        Assert-SetupFailsUnchanged
    }
    Invoke-Test 'invalid existing keys are rejected before any env writes' {
        Set-DosthEnvValues $envPath ([ordered]@{ ADMIN_TOTP_ENCRYPTION_KEY='invalid-base64' })
        Assert-SetupFailsUnchanged
    }
    Invoke-Test 'complete existing env is preserved byte for byte and ignores stale process secrets' {
        Set-DosthEnvValues $envPath ([ordered]@{ DB_PASSWORD=$script:dbSecret; RABBITMQ_PASSWORD=$script:brokerSecret; JWT_SECRET=$script:jwtSecret; ADMIN_TOTP_ENCRYPTION_KEY=$script:totpSecret })
        $before=[Convert]::ToBase64String([IO.File]::ReadAllBytes($envPath))
        $result=Invoke-FixtureSetup; Assert-Test $result.Success
        Assert-Test ([Convert]::ToBase64String([IO.File]::ReadAllBytes($envPath)) -ceq $before)
        Assert-Test ($env:DB_PASSWORD -ceq 'fixture-stale-process-value')
        Assert-NoSecretOutput $result.Transcript
    }
    Invoke-Test 'partial existing env preserves valid values and unrelated lines' {
        Set-DosthEnvValues $envPath ([ordered]@{ DB_PASSWORD=$script:dbSecret; JWT_SECRET=$script:jwtSecret })
        [IO.File]::AppendAllText($envPath, "# keep this comment`nCUSTOM_VALUE=keep-this-value`n")
        $result=Invoke-FixtureSetup; Assert-Test $result.Success
        $values=Read-DosthEnvFile $envPath
        Assert-Test ($values['DB_PASSWORD'] -ceq $script:dbSecret -and $values['JWT_SECRET'] -ceq $script:jwtSecret)
        Assert-Test ($values['CUSTOM_VALUE'] -ceq 'keep-this-value')
        Assert-Test ([IO.File]::ReadAllText($envPath).Contains('# keep this comment'))
        Assert-NoSecretOutput $result.Transcript
    }
    Invoke-Test 'fresh setup generates independent valid secrets and rerun preserves them' {
        $script:state.Volumes=@(); $script:state.Containers=@(); Save-Fixture
        Remove-Item -LiteralPath $envPath
        $result=Invoke-FixtureSetup; Assert-Test $result.Success
        $values=Read-DosthEnvFile $envPath
        Assert-Test ($values['DB_PASSWORD'] -cmatch '^[a-f0-9]{64}$')
        Assert-Test ($values['RABBITMQ_PASSWORD'] -cmatch '^[a-f0-9]{64}$')
        Assert-Test ($values['DB_PASSWORD'] -cne $values['RABBITMQ_PASSWORD'])
        Assert-Test (Test-DosthBase64Secret $values['JWT_SECRET'])
        Assert-Test (Test-DosthBase64Secret $values['ADMIN_TOTP_ENCRYPTION_KEY'])
        Assert-Test ($values['JWT_SECRET'] -cne $values['ADMIN_TOTP_ENCRYPTION_KEY'])
        foreach ($name in @('DB_PASSWORD', 'RABBITMQ_PASSWORD', 'JWT_SECRET', 'ADMIN_TOTP_ENCRYPTION_KEY')) {
            Assert-Test (-not $result.Transcript.Contains([string]$values[$name]))
        }
        $before=[IO.File]::ReadAllText($envPath)
        Assert-Test ((Invoke-FixtureSetup).Success)
        Assert-Test ([IO.File]::ReadAllText($envPath) -ceq $before)
        Assert-NoSecretOutput $result.Transcript
    }
    Invoke-Test 'failed volume inspection cannot trigger secret generation' {
        $script:state.FailOperation='volume'; Save-Fixture
        Assert-SetupFailsUnchanged
    }
    Invoke-Test 'unsafe dotenv literals fail safely instead of changing credential semantics' {
        Set-FixtureEntry 0 POSTGRES_PASSWORD 'fixture-$needs-escaping'; Set-FixtureEntry 2 DB_PASSWORD 'fixture-$needs-escaping'
        Assert-SetupFailsUnchanged
    }
    Invoke-Test 'legacy fallback without any API password fails safely' {
        Set-FixtureEntry 1 RABBITMQ_DEFAULT_PASS -Remove; Set-FixtureEntry 2 RABBITMQ_PASSWORD -Remove
        Assert-SetupFailsUnchanged
    }
    Invoke-Test 'invalid environment JSON shape fails safely' {
        $script:state.Containers[0].Config.Env='POSTGRES_PASSWORD=not-an-array'; Save-Fixture
        Assert-RecoveryFails { Get-DosthContainerEnvValue dosth-fixture db POSTGRES_PASSWORD }
    }

    Invoke-Test 'Windows PowerShell legacy native binding strips template and shell quotes' -Group Startup -Body {
        $template = '{{index .Config.Labels "com.dosth.local-dev"}}'
        $shellCheck = 'test -n "$GOOGLE_MAPS_API_KEY"'
        $raw = @(& $nativeShell -NoLogo -NoProfile -NonInteractive -ExecutionPolicy Bypass -File $fixturePath argv $template $shellCheck)
        Assert-Test ($global:LASTEXITCODE -eq 0)
        $actual = ConvertFrom-Json -InputObject ($raw -join "`n")
        Assert-Test ($actual.Count -eq 3)
        if ($env:OS -eq 'Windows_NT' -and $PSVersionTable.PSVersion.Major -eq 5) {
            Assert-Test (-not $actual[1].Contains('"') -and -not $actual[2].Contains('"'))
        }
    }
    Invoke-Test 'managed stopped containers pass JSON ownership checks without adoption' -Group Startup -Body {
        Prepare-StartupFixture
        Assert-StartupBarrier (Invoke-FixtureStart -AllowWorkflowRecovery)
    }
    Invoke-Test 'managed running containers pass JSON ownership checks' -Group Startup -Body {
        Prepare-StartupFixture
        foreach ($container in $script:state.Containers) { $container.State.Status='running' }; Save-Fixture
        Assert-StartupBarrier (Invoke-FixtureStart -AllowWorkflowRecovery)
    }
    Invoke-Test 'missing portable label still requires explicit project adoption' -Group Startup -Body {
        Prepare-StartupFixture
        $script:state.Containers[0].Config.Labels.PSObject.Properties.Remove('com.dosth.local-dev'); Save-Fixture
        Assert-StartupBlocked (Invoke-FixtureStart -AllowWorkflowRecovery) 'not marked as managed'
    }
    Invoke-Test 'verified legacy project can be explicitly adopted' -Group Startup -Body {
        Prepare-StartupFixture
        $script:state.Containers[0].Config.Labels.PSObject.Properties.Remove('com.dosth.local-dev'); Save-Fixture
        Assert-StartupBarrier (Invoke-FixtureStart -AllowWorkflowRecovery -AdoptExistingProject)
    }
    Invoke-Test 'false portable label is treated as legacy' -Group Startup -Body {
        Prepare-StartupFixture
        $script:state.Containers[0].Config.Labels.'com.dosth.local-dev'='false'; Save-Fixture
        Assert-StartupBlocked (Invoke-FixtureStart -AllowWorkflowRecovery) 'not marked as managed'
    }
    Invoke-Test 'adoption cannot bypass a foreign Compose project label' -Group Startup -Body {
        Prepare-StartupFixture
        $script:state.IgnoreFilters=$true
        $script:state.Containers[0].Config.Labels.'com.docker.compose.project'='dosth-other'; Save-Fixture
        Assert-StartupBlocked (Invoke-FixtureStart -AllowWorkflowRecovery -AdoptExistingProject) 'Compose ownership'
    }
    Invoke-Test 'adoption cannot bypass an unexpected Compose service label' -Group Startup -Body {
        Prepare-StartupFixture
        $script:state.Containers[0].Config.Labels.'com.docker.compose.service'='unrelated-service'; Save-Fixture
        Assert-StartupBlocked (Invoke-FixtureStart -AllowWorkflowRecovery -AdoptExistingProject) 'Compose ownership'
    }
    Invoke-Test 'adoption cannot bypass a one-off container' -Group Startup -Body {
        Prepare-StartupFixture
        $script:state.Containers[0].Config.Labels | Add-Member -NotePropertyName 'com.docker.compose.oneoff' -NotePropertyValue 'True'; Save-Fixture
        Assert-StartupBlocked (Invoke-FixtureStart -AllowWorkflowRecovery -AdoptExistingProject) 'Compose ownership'
    }
    Invoke-Test 'adoption cannot bypass malformed inspection JSON' -Group Startup -Body {
        Prepare-StartupFixture
        $script:state.InvalidJson=$true; Save-Fixture
        Assert-StartupBlocked (Invoke-FixtureStart -AllowWorkflowRecovery -AdoptExistingProject) 'invalid JSON'
    }
    Invoke-Test 'native inspection failure blocks startup and redacts diagnostics' -Group Startup -Body {
        Prepare-StartupFixture
        $script:state.FailOperation='inspect'; Save-Fixture
        Assert-StartupBlocked (Invoke-FixtureStart -AllowWorkflowRecovery -AdoptExistingProject) 'Docker inspection failed'
    }
    Invoke-Test 'unrelated host port conflict blocks startup' -Group Startup -Body {
        Prepare-StartupFixture
        $script:state.ListenPorts=@(5432); Save-Fixture
        Assert-StartupBlocked (Invoke-FixtureStart -AllowWorkflowRecovery) 'Port 5432 is in use by another project'
    }
    Invoke-Test 'verified project port binding is accepted' -Group Startup -Body {
        Prepare-StartupFixture
        $script:state.ListenPorts=@(5432)
        $script:state.PortBindings=@([pscustomobject]@{ContainerId=('a' * 64); Value='5432/tcp -> 127.0.0.1:5432'}); Save-Fixture
        Assert-StartupBarrier (Invoke-FixtureStart -AllowWorkflowRecovery)
    }
    Invoke-Test 'native port inspection failure blocks startup safely' -Group Startup -Body {
        Prepare-StartupFixture
        $script:state.FailOperation='port'; Save-Fixture
        Assert-StartupBlocked (Invoke-FixtureStart -AllowWorkflowRecovery) 'Docker inspection failed'
    }
    Invoke-Test 'persistent database workflow recovery still requires explicit approval' -Group Startup -Body {
        Prepare-StartupFixture
        Assert-StartupBlocked (Invoke-FixtureStart) 'Startup can run booking or outbox recovery'
    }
    Invoke-Test 'API-only mode retains the workflow recovery safeguard' -Group Startup -Body {
        Prepare-StartupFixture
        Assert-StartupBlocked (Invoke-FixtureStart -ApiOnly) 'Startup can run booking or outbox recovery'
    }
    Invoke-Test 'fresh project passes startup preflight without workflow recovery approval' -Group Startup -Body {
        Prepare-StartupFixture
        $script:state.Volumes=@(); $script:state.Containers=@(); Save-Fixture
        Assert-StartupBarrier (Invoke-FixtureStart)
    }
    Invoke-Test 'API-only mode still requires running dependency services' -Group Startup -Body {
        Prepare-StartupFixture
        Assert-StartupBlocked (Invoke-FixtureStart -AllowWorkflowRecovery -ApiOnly) 'requires db, redis, and rabbitmq'
    }
    Invoke-Test 'API-only mode retains no-deps and selects only api' -Group Startup -Body {
        Prepare-StartupFixture
        foreach ($container in $script:state.Containers) { $container.State.Status='running' }; Save-Fixture
        $result=Invoke-FixtureStart -AllowWorkflowRecovery -ApiOnly
        Assert-StartupBarrier $result up
        Assert-Test ($result.Operations[0] -contains '--no-deps' -and $result.Operations[0][-1] -eq 'api')
    }
    Invoke-Test 'JSON API environment accepts disabled Maps and enabled workflow flags' -Group Startup -Body {
        Assert-Test ((Get-DosthApiEnvironmentStatus -Container (New-ApiStatusFixture)) -ceq 'disabled')
    }
    Invoke-Test 'JSON API environment verifies enabled Maps without returning its key' -Group Startup -Body {
        $container=New-ApiStatusFixture
        $container.Config.Env=@($container.Config.Env | Where-Object {$_ -notlike 'GOOGLE_MAPS_ENABLED=*'}) + @('GOOGLE_MAPS_ENABLED=true', ('GOOGLE_MAPS_API_KEY='+$script:diagnosticSecret))
        $transcript=@(Get-DosthApiEnvironmentStatus -Container $container *>&1) | Out-String
        Assert-NoSecretOutput $transcript
        Assert-Test ($transcript.Trim() -ceq 'enabled')
    }
    Invoke-Test 'JSON API environment rejects missing empty and template Maps keys' -Group Startup -Body {
        foreach ($key in @($null, '', ' ', 'YOUR_OWN_GOOGLE_MAPS_API_KEY')) {
            $container=New-ApiStatusFixture
            $container.Config.Env=@($container.Config.Env | Where-Object {$_ -notlike 'GOOGLE_MAPS_ENABLED=*'}) + @('GOOGLE_MAPS_ENABLED=true')
            if ($null -ne $key) { $container.Config.Env += 'GOOGLE_MAPS_API_KEY='+$key }
            Assert-RecoveryFails { Get-DosthApiEnvironmentStatus -Container $container }
        }
    }
    Invoke-Test 'JSON API environment rejects invalid Maps enablement' -Group Startup -Body {
        $container=New-ApiStatusFixture
        $container.Config.Env=@($container.Config.Env | Where-Object {$_ -notlike 'GOOGLE_MAPS_ENABLED=*'}) + @('GOOGLE_MAPS_ENABLED=invalid')
        Assert-RecoveryFails { Get-DosthApiEnvironmentStatus -Container $container }
    }
    Invoke-Test 'JSON API environment preserves all three workflow flag checks' -Group Startup -Body {
        foreach ($name in @('HELPER_WORKFLOWS_ENABLED','HELPER_WORKFLOWS_FANOUT_ENABLED','HELPER_WORKFLOWS_LIFECYCLE_ENABLED')) {
            $container=New-ApiStatusFixture
            $container.Config.Env=@($container.Config.Env | Where-Object {-not $_.StartsWith($name+'=')})
            Assert-RecoveryFails { Get-DosthApiEnvironmentStatus -Container $container }
            $container.Config.Env += $name+'=false'
            Assert-RecoveryFails { Get-DosthApiEnvironmentStatus -Container $container }
        }
    }

    Write-Host ('Portable development tests ({0}): {1} passed; {2} failed; PowerShell {3}.' -f $Suite, $script:passed, $script:failed.Count, $PSVersionTable.PSVersion)
    if ($script:failed.Count -gt 0) { exit 1 }
} finally {
    Remove-Item Alias:docker -ErrorAction SilentlyContinue
    if ($null -ne $previousAlias) { Set-Alias -Name docker -Value $previousAlias.Definition -Scope Script }
    Remove-Item Alias:git -ErrorAction SilentlyContinue
    if ($null -ne $previousGitAlias) { Set-Alias -Name git -Value $previousGitAlias.Definition -Scope Script }
    foreach ($name in $savedEnvironment.Keys) {
        [Environment]::SetEnvironmentVariable($name, $savedEnvironment[$name], 'Process')
    }
    # Only remove this run's unique, resolved fixture directory inside the temp root.
    if (Test-Path -LiteralPath $testRoot) {
        $resolved = [IO.Path]::GetFullPath($testRoot)
        $tempBase = [IO.Path]::GetFullPath([IO.Path]::GetTempPath()).TrimEnd([IO.Path]::DirectorySeparatorChar) + [IO.Path]::DirectorySeparatorChar
        if (-not $resolved.StartsWith($tempBase, [StringComparison]::OrdinalIgnoreCase) -or
            (Split-Path -Leaf $resolved) -notmatch '^dosth-credential-tests-[a-f0-9]{32}$') {
            throw 'Refusing to remove a fixture directory outside the expected temporary path.'
        }
        Remove-Item -LiteralPath $resolved -Recurse -Force
    }
}
