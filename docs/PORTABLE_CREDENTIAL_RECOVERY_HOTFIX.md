# Portable Docker credential recovery hotfix

Investigation date: 2026-12-20. Branch: `fix/portable-docker-credential-recovery`.
Fetched `origin/main` and confirmed the base is `948ed7f0aa7c9b1c3c58a3e9f809291feb87f48d`.
The patch is uncommitted. Nothing has been pushed and no PR has been created.

## Exact root cause

Line numbers in this section refer to `948ed7f` and PR #66, before the patch.

`scripts/dev-common.ps1:233` contains the failing statement:

```powershell
$containerId = (& docker ps --all --filter $projectFilter --filter $serviceFilter --format '{{.ID}}' 2>$null | Select-Object -First 1)
```

On Windows PowerShell 5.1, `Select-Object -First 1` stops the upstream native producer as soon as it receives an ID. The live diagnostic received a nonempty `System.String` container ID, but the interrupted Docker invocation left `$LASTEXITCODE = -1`. Consequently, the guard at line 234 returned `$null`. The Docker inspection at line 235 and environment parsing at lines 237-240 were never reached. `scripts/setup-dev.ps1:51-53` then reported that `DB_PASSWORD` could not be recovered. The same helper also affected broker recovery at line 51 and JWT/TOTP recovery at line 65.

The diagnostic established the following:

- **Arguments:** Docker resolved to the native application. Both Compose filters were valid single arguments; project and service labels matched. The inspection template was supplied as one argument, and direct template extraction succeeded.
- **Exit code/output capture:** fully capturing `docker ps` returned exit code 0. Adding the early-terminating `Select-Object` pipeline returned the ID but left exit code -1. Recovery failed at the first guard.
- **Redirection:** suppressing stderr did not cause the observed early return. Separately, Windows PowerShell can promote native stderr into a terminating error under `ErrorActionPreference = Stop`; the new reader suppresses native diagnostics locally and evaluates the actual exit code.
- **Scope:** native commands update the global `LASTEXITCODE`. A separate scope probe confirmed that an inherited local variable can mask it: local exit code 73 remained 73 while a native success set the global value to 0. The patch captures `global:LASTEXITCODE` immediately and tests both success and failure with a caller-local value. Scope masking was not the observed PR #66 failure; the breakpoint observed the interrupted invocation's -1.
- **Environment parsing:** direct template output had 12 entries and successfully exposed the requested variable in memory. JSON extraction also succeeded. The old parser was not reached, so Docker template parsing was not the cause. The new parser uses exact, case-sensitive variable prefixes, splits only at the first `=`, and rejects duplicate entries.

## PR #66 regression evidence

Local Git history identifies PR #66's merge as `efa231ca1b1ac33d24f9780e7fbeed93ce1c892c` and its implementation commit as `fc21b335e0c891cc24d8ec4377f06913d13941a4`. `git blame 948ed7f -L 225,244 -- scripts/dev-common.ps1` attributes the entire original helper to that implementation commit. The helper and setup script are unchanged between the PR #66 merge and the hotfix base.

The PR #66 CI additions validate Compose and parse PowerShell syntax. They do not invoke setup/recovery against existing containers. The existing `check-dev.ps1` health smoke script checks a configured, running stack and does not exercise missing-credential recovery. No dedicated portable recovery smoke suite existed in the inspected tree. The GitHub connector returned 404 for this private PR; attribution above comes from local commit objects and the fetched main ref, not a claim of remote CI success.

The native Docker fixture was also run against a temporary snapshot of the original PR #66 scripts:

| Probe | Original PR #66 | Hotfix |
| --- | --- | --- |
| Credential recovered | false | true |
| Docker inspect reached | false | true |

## Implementation and changed files

| File | Change |
| --- | --- |
| `scripts/dev-common.ps1` | Drain native stdout before checking the global exit code; suppress diagnostic contents; inspect container JSON; verify exact container ID, project and service ownership; reject multiple candidates, one-off containers and duplicate environment entries; validate volume mounts and broker provenance; compare API/service credentials. |
| `scripts/setup-dev.ps1` | Use the native reader for volume discovery, recover all candidates before persistence, preserve existing non-template values, reject conflicts and unsafe dotenv representations, and validate all four candidate secrets before any recovered value is written. |
| `scripts/start-dev.ps1` | Read portable ownership from validated inspection JSON, retain explicit legacy adoption, port checks, workflow recovery approval and API-only dependency/no-deps safeguards. |
| `scripts/check-dev.ps1` | Validate Maps/workflow environment and read the image name from the same owned API container JSON, avoiding native shell quoting. |
| `scripts/tests/test-credential-recovery.ps1` | Deterministic regression suite using copied tracked setup inputs in a unique temporary repository. Supports a probe against a supplied baseline source tree. |
| `scripts/tests/fixtures/docker.ps1` | Native Docker/Git stand-in for read-only query fixtures, argument probes and a rejecting service-operation barrier. It never delegates to Docker or performs a service operation. |
| CI integration | Deferred to a separate PR following team review. The existing shared CI workflow remains unchanged. |
| `docs/LOCAL_DEVELOPMENT_SETUP.md` | Document recovery checks, conservative legacy fallback, safe diagnostics, limitations and mock test commands. |
| `docs/PORTABLE_CREDENTIAL_RECOVERY_HOTFIX.md` | This investigation, validation evidence and publication handoff. |

Running and stopped containers are discovered with `ps --all --no-trunc`. Recovery checks JSON ownership again after listing. Multiple candidates fail safely rather than choosing the first. Database and RabbitMQ sources must mount the selected project's expected persistent volumes at their expected destinations.

The legacy RabbitMQ fallback is permitted only when `RABBITMQ_DEFAULT_PASS` is absent, the API and broker are verified service containers of the selected project, the broker mounts the expected RabbitMQ volume, the API username matches the broker's explicitly configured default username, and the API broker hostname is an alias on their shared Docker network identity. Missing broker/user/network evidence or conflicting passwords fail before persistence. No default password or username is guessed. The inspected local broker currently exposes its default password; the missing-variable legacy case is verified with fixtures.

The existing dotenv reader/writer is deliberately retained. Automatic persistence accepts only letters, digits and `_./+=:@%!?-`; other recovered values fail without writing and require deliberate manual restoration. This avoids silently altering credentials through dotenv interpolation or escaping. Docker documents interpolation and literal quoting in its [environment-file syntax reference](https://docs.docker.com/compose/how-tos/environment-variables/variable-interpolation/#env-file-syntax). The JSON extraction helper itself preserves arbitrary literal values and embedded `=` characters.

## Before/after local diagnostics

All comparisons and validations below used values only in memory. No credential value was printed.

| Diagnostic | Before | After |
| --- | --- | --- |
| Selected Compose project | `dosth-backend-team` | same |
| Matching database containers | 1 | 1 |
| Direct Docker listing exit code | 0 | 0 |
| Direct template entries | 12 | unchanged container configuration |
| Independent template extraction | true | previously verified |
| Independent JSON extraction | true | true |
| Script database recovery | false | true |
| API/database password agreement | previously confirmed | true |
| RabbitMQ credential recovery | blocked by database failure | true |
| JWT decoded length is 32 bytes | blocked by database failure | true |
| Admin TOTP key decoded length is 32 bytes | blocked by database failure | true |
| Real `.env` written | no | no; before/after file hash equal |

The final write-free setup preflight found four missing/template credentials in the real `.env`. All recovered values passed automatic dotenv validation, no existing `.env` conflicts were found, and the combined candidate configuration passed secret validation. The real file remained unchanged.

The inspected project's database, broker and API containers were stopped (`exited`). No service was started to obtain these results. Configuration provenance and matching configured values do not prove authentication against persisted database/broker state; no live authentication test was performed.

## Regression validation

The final Windows PowerShell **5.1.26100.10248** run passed **41 tests with 0 failures**. This includes caller-local exit-code masking, native error preference isolation, and redaction across all output streams. The earlier 38-case run also passed with 0 failures before those three cases were added.

Coverage includes running/stopped containers, exact ownership filters and inspection labels, foreign project isolation, JSON extraction, literal/embedded-equals parsing, missing variables, native list/inspect failures, warning stderr, malformed JSON, duplicate candidates/environment entries, identity mismatch, one-off containers, legacy fallback and rejected provenance, API/service credential conflicts, existing `.env` conflicts/preservation, unavailable credentials with each persistent volume type, invalid keys before persistence, fresh setup/rerun, unsafe dotenv values and secret redaction.

All seven relevant developer/test scripts passed the Windows PowerShell parser; `git diff --check` passed. No PowerShell 7 executable was found on PATH or in the inspected standard installation locations. PowerShell 7 validation remains pending. Automated CI integration is deferred to a separate PR. Existing Maven integration tests and live health smoke tests were not run because this patch changes no Java code and those checks require services/database access outside this task's authorized validation scope.

## Security and data preservation

- The real ignored `.env` was never written or replaced. Read-only recovery confirmed its file hash was unchanged.
- Final before/after read-only verification confirmed all container IDs and volume names were preserved, and the selected project's container status, start/finish timestamps and restart counts were unchanged. Its database, broker and API remained stopped.
- Existing credentials were read only into process memory. No rotation, replacement-secret generation for existing volumes, credential output or secret-containing diagnostic logs were performed.
- Regression tests use synthetic credentials and isolated temporary files. Their native shim permits only the mock operations above, restores process variables, and checks the resolved temporary path before recursive cleanup.
- No Docker resources were created, started, stopped, recreated or removed. No container exec, database query, data reset or volume deletion was performed.
- No Java, REST API, Flyway, Compose service definition, `.env.example`, Mobile or production infrastructure file was changed.
- No Git commit, push or PR creation was performed. Publication and changes to the real local environment remain separately authorized steps.

## Safe local commands

Run fixture tests from the repository root in **PowerShell**; this needs no Docker resources or real `.env` access:

```powershell
powershell.exe -NoProfile -ExecutionPolicy Bypass -File .\scripts\tests\test-credential-recovery.ps1
```

Read-only credential validation from **PowerShell**, with no values printed and no files written:

```powershell
powershell.exe -NoProfile -ExecutionPolicy Bypass -Command {
    . .\scripts\dev-common.ps1
    $credentials = Get-DosthProjectCredentials -ProjectName (Get-DosthDevProjectName)
    Assert-DosthEnvSecrets -Values $credentials
    Remove-Variable credentials
}
```

Only after **separate approval to write recovered values to the real ignored `.env`**, run in **PowerShell**:

```powershell
powershell.exe -NoProfile -ExecutionPolicy Bypass -File .\scripts\setup-dev.ps1 -SkipMaps
```

That setup command validates configuration and does not start services. The execution-policy switch affects only its child process. No startup command is included in this handoff; service startup/adoption and workflow recovery need their own approval. Do not run credential-returning helpers without assigning their result, enable secret tracing, reset data, or remove volumes to resolve a recovery failure.

## Proposed commit and PR description

Commit message:

```text
fix(dev): use validated Docker JSON for recovery and ownership checks
```

PR title: **Fix portable Docker recovery and ownership inspection on PowerShell**

Proposed description:

> Existing local projects could fail credential recovery when `Select-Object -First 1` interrupted native Docker output, and startup could fail when Windows PowerShell 5.1 stripped quotes from the ownership-label Go template. Capture stdout completely and reuse validated Docker JSON for credential recovery, startup ownership, and API environment checks.
>
> Preserve configured credentials and persistent data; reject ambiguous containers, conflicting values, invalid keys and unsafe dotenv representations. Permit legacy RabbitMQ recovery only with verified project, volume, username and network evidence. Retain explicit project adoption, port conflict detection, workflow recovery approval, and API-only dependency/no-deps safeguards. Add native Docker fixture tests. Automated cross-platform CI integration is deferred.
>
> Validation: 41 credential tests and 24 startup/quoting regressions pass on Windows PowerShell 5.1; all 13 PowerShell files parse successfully. Native argv probes reproduce embedded-quote loss. The original PR #66 recovery probe fails before inspection and the patched probe succeeds. Real `.env` remains unchanged; startup tests stop at a native fixture barrier and use no Docker resources. PowerShell 7/remote CI and live authentication remain unverified. No Java, API, migration or production changes.

## Windows PowerShell native quoting follow-up

The original `scripts/start-dev.ps1:79` passed this Go template as a native Docker argument:

```text
{{index .Config.Labels "com.dosth.local-dev"}}
```

A Windows PowerShell 5.1 native argv probe confirmed that the child process receives:

```text
{{index .Config.Labels com.dosth.local-dev}}
```

The embedded quotes are consumed by legacy native command-line binding. PowerShell's single-quoted source string does not preserve those embedded quotes in the native process's argument. This explains the invalid Docker ownership-label template independently of the earlier `Select-Object -First` credential recovery defect. A direct native probe likewise changed `test -n "$GOOGLE_MAPS_API_KEY"` into `test -n $GOOGLE_MAPS_API_KEY`.

The JSON reader is now shared as `Get-DosthInspectedContainer`. Both recovery and startup use its exact ID/project/service and one-off validation. Startup reads `Config.Labels.'com.dosth.local-dev'` in PowerShell from that object. Missing/false portable labels still require `-AdoptExistingProject`; invalid inspection, foreign project/service labels and one-off containers always fail. The credential recovery checks and volume/key validation remain intact.

Startup uses the secure native reader for its read-only volume, Compose config/list, port and running-service queries. Native inspection failures cannot fall through into adoption or service operations. Port ownership still comes from the selected project's verified containers. The existing workflow-recovery gate, API-only running dependency checks, and `--no-deps` behavior are preserved. A small host-listener reader allows deterministic port fixtures without opening sockets or relying on this computer's occupied ports.

### Remaining PowerShell script audit

All 11 production PowerShell scripts and both test/fixture scripts were inspected and parsed.

| Location | Finding and action |
| --- | --- |
| Original `start-dev.ps1:79` | Confirmed embedded-quote loss in the ownership Go template. Replaced with validated JSON inspection. |
| Original `check-dev.ps1:56-58` | Maps shell expression contains embedded quotes affected by the same binding. Replaced with JSON environment validation; missing, empty, whitespace-only and template keys fail when enabled. |
| Original `check-dev.ps1:67-69` | Workflow shell expression contains the same fragile quotes. Replaced with exact validation of the same three environment flags. |
| Original `check-dev.ps1:114` | Image field template has no embedded quotes, so it does not exhibit this defect. Reused the validated API inspection JSON for consistency. |
| `dev-common.ps1`, `setup-dev.ps1`, `start-dev.ps1`, `stop-dev.ps1` remaining Docker templates | Field-only `{{.ID}}`, `{{.Names}}`, `{{.Name}}`, and `{{.ServerVersion}}` contain no embedded quotes. No quoting change required. |
| `test-kyc.ps1` | Compose JSON output and the generated alphanumeric SQL schema command have no embedded double-quoted native payload. Not executed; it requires database resources. |
| Helper test runners | Git/Maven arguments contain no embedded quoted payload in the inspected calls. Not executed; they require isolated databases. |
| `admin-auth-smoke-test.ps1` | Redis keys/patterns are separate arguments; authentication uses PowerShell HTTP commands. No matching quoting defect found. Not executed. |
| `setup-dev-secrets.ps1`, `simulate-payment-webhook.ps1` | No relevant native payload quoting. Not executed; no secret provisioning or webhook calls were performed. |
| `check-dev.ps1` curl CORS calls | Headers are individual arguments without embedded quote characters. No matching quoting defect found. No HTTP requests were performed. |

Additional tests use a native Docker/Git stand-in, copied scripts and synthetic host listener data. Startup is stopped at a fixture barrier before planned pull/build/start operations; no real Docker command or service operation is performed. Tests cover managed running/stopped ownership, explicit adoption, invalid project/service/one-off/JSON/native results, port conflicts and owned ports, workflow recovery approval, fresh startup preflight, API-only dependencies/no-deps and Maps/workflow JSON checks.

Final results on Windows PowerShell **5.1.26100.10248**:

| Check | Result |
| --- | --- |
| Original credential regression suite (`-Suite Credentials`) | **41 passed, 0 failed** |
| Additional startup/native quoting suite (`-Suite Startup`) | **24 passed, 0 failed** |
| PowerShell parser | **13 scripts, 0 errors** |
| `git diff --check` | passed |
| Real `.env` hash, byte length and last-write timestamp | unchanged |
| PowerShell 7 / remote CI / real Backend startup | not run |

Reproduce either group from the repository root in **PowerShell**, using `powershell.exe -NoProfile -ExecutionPolicy Bypass -File .\scripts\tests\test-credential-recovery.ps1 -Suite Credentials` or the same command with `-Suite Startup`. Run both groups manually by omitting `-Suite`. Automated CI integration is deferred to a separate PR.

No real `.env` write, credential change, Docker resource operation, Backend startup, commit, push or PR creation is authorized or performed by this follow-up.
