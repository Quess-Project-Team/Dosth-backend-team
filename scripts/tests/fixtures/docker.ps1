# Native Docker stand-in. Reads synthetic fixtures only; never invokes Docker.
$ErrorActionPreference = 'Stop'
$ProgressPreference = 'SilentlyContinue'
$arguments = @($args)
try {
    $state = Get-Content -LiteralPath $env:DOSTH_TEST_DOCKER_STATE -Raw | ConvertFrom-Json
    $call = ConvertTo-Json -InputObject $arguments -Compress
    [IO.File]::AppendAllText($env:DOSTH_TEST_DOCKER_CALLS, $call + [Environment]::NewLine)
    $operation = if ($arguments[0] -eq 'volume') { 'volume' } else { $arguments[0] }
    if ($state.FailOperation -eq $operation) {
        if ($state.FailureStdout) { [Console]::Out.WriteLine([string]$state.FailureStdout) }
        [Console]::Error.WriteLine([string]$state.DiagnosticSecret)
        exit 23
    }
    if ($state.WarnOperation -eq $operation) {
        [Console]::Error.WriteLine([string]$state.DiagnosticSecret)
    }
    switch ($operation) {
        'argv' { [Console]::Out.WriteLine((ConvertTo-Json -InputObject $arguments -Compress)) }
        'ps' {
            $project = ''
            $service = ''
            foreach ($argument in $arguments) {
                if ($argument.StartsWith('label=com.docker.compose.project=')) { $project = $argument.Substring(33) }
                if ($argument.StartsWith('label=com.docker.compose.service=')) { $service = $argument.Substring(33) }
            }
            foreach ($container in $state.Containers) {
                if (-not $state.IgnoreFilters -and
                    ($container.Config.Labels.'com.docker.compose.project' -cne $project -or
                     $container.Config.Labels.'com.docker.compose.service' -cne $service)) { continue }
                if ($arguments -notcontains '--all' -and $container.State.Status -ne 'running') { continue }
                $id = [string]$container.Id
                if ($arguments -notcontains '--no-trunc') { $id = $id.Substring(0, 12) }
                [Console]::Out.WriteLine($id)
                [Console]::Out.Flush()
            }
            # Ensure Select-Object -First interrupts a still-running native producer.
            if ($state.ListDelayMilliseconds -gt 0) { Start-Sleep -Milliseconds $state.ListDelayMilliseconds }
        }
        'inspect' {
            if ($state.InvalidJson) {
                [Console]::Out.WriteLine('invalid-json-' + [string]$state.DiagnosticSecret)
                break
            }
            $id = [string]$arguments[-1]
            $containers = @($state.Containers | Where-Object { $_.Id.StartsWith($id) })
            if ($arguments -contains '--format') {
                foreach ($container in $containers) {
                    foreach ($entry in $container.Config.Env) { [Console]::Out.WriteLine([string]$entry) }
                }
            } else {
                if ($state.InspectIdMismatch -and $containers.Count -gt 0) { $containers[0].Id = ('f' * 64) }
                [Console]::Out.WriteLine((ConvertTo-Json -InputObject $containers -Depth 15 -Compress))
            }
        }
        'volume' {
            if ($arguments.Count -lt 2 -or $arguments[1] -ne 'ls') { throw 'Only volume listing is allowed.' }
            foreach ($volume in $state.Volumes) { [Console]::Out.WriteLine([string]$volume) }
        }
        'compose' {
            if ($arguments -contains 'pull' -or $arguments -contains 'build' -or $arguments -contains 'up') {
                # A test may reach this barrier, but no service operation is simulated or delegated.
                [Console]::Out.WriteLine('fixture-service-operation-blocked')
                exit 91
            }
            if ($arguments[1] -eq 'version') {
                [Console]::Out.WriteLine('fixture-compose-v2')
            } elseif ($arguments -contains 'ps') {
                $projectIndex = [Array]::IndexOf($arguments, '--project-name')
                if ($projectIndex -lt 0) { throw 'An explicit Compose project is required.' }
                $project = $arguments[$projectIndex + 1]
                foreach ($container in $state.Containers) {
                    if (-not $state.IgnoreFilters -and $container.Config.Labels.'com.docker.compose.project' -cne $project) { continue }
                    if ($arguments -notcontains '--all' -and $container.State.Status -ne 'running') { continue }
                    if ($arguments -contains '--services') {
                        [Console]::Out.WriteLine([string]$container.Config.Labels.'com.docker.compose.service')
                    } else {
                        [Console]::Out.WriteLine([string]$container.Id)
                    }
                }
            } elseif ($arguments -notcontains 'config') {
                throw 'Only Compose version/config/ps and the service-operation barrier are allowed.'
            }
        }
        'port' {
            foreach ($binding in $state.PortBindings) {
                if ($binding.ContainerId -ceq $arguments[-1]) { [Console]::Out.WriteLine([string]$binding.Value) }
            }
        }
        '-C' {
            if ($arguments.Count -ne 5 -or $arguments[2] -ne 'rev-parse' -or
                $arguments[3] -ne '--short' -or $arguments[4] -ne 'HEAD') { throw 'Unexpected mock Git request.' }
            [Console]::Out.WriteLine('948ed7f')
        }
        'info' { [Console]::Out.WriteLine('fixture-engine') }
        default { throw 'Unexpected Docker operation.' }
    }
    exit 0
} catch {
    [Console]::Error.WriteLine('Mock Docker rejected the request; details suppressed.')
    exit 90
}
