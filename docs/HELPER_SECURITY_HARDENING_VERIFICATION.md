# Helper security hardening verification - 4 December 2026

## Scope and baseline

Development branch: `fix/helper-backend-security-performance-hardening`.
Baseline: `aed5226b110582ecc23751d327ed310650741c12` (`main`).
The initial working tree was clean. Existing branches and the unpublished
`7913bc749d05da67353a17166ed3cf03b43b19d9` commit were preserved.

The only production changes are in `AdminHelperController` and
`HelperManagementService`. No authentication, payment, Customer, shared entity,
frontend, mobile, dependency, CI or migration implementation was changed.

## H-SEC-001

Previously, `GET /api/v1/admin/helpers` and
`GET /api/v1/admin/helpers/{id}` trusted the JWT ADMIN role without checking
the current administrator account. Both controller entry points now invoke
the existing `HelperManagementService.requireActiveAdmin` guard before any
directory query or Helper ID parsing.

The guard requires a positive numeric subject, an existing database account,
current ADMIN role and ACTIVE status. It retains the existing controlled 403
`ResponseStatusException` convention. The shared exception handler currently
serializes these service denials with `REQUEST_FAILED`; filter-chain role
and authentication errors retain their existing separate conventions.

The guard was made public and read-only transactional for reuse by the read
entry points. Existing profile update/deactivation calls still use the same
guard. Response DTOs, directory ordering, target account/approval reporting,
profile mutation, deactivation and audit behavior remain unchanged.

The directory currently returns the complete `data` envelope. It has no
server-side filter or pagination contract. This change does not introduce one.

## Regression coverage

New `helpers/AdminHelperCurrentAccountAuthorizationTest` covers malformed and
missing identities, nonpositive/overflowing IDs, missing accounts, current
role/status restrictions and authorization before directory access/ID parsing.

New `helpers/AdminHelperCurrentAccountAuthorizationIntegrationTest` uses real
signed JWTs, real database authorization and rollback-only fixtures. It covers
ACTIVE Admin success, suspension/deactivation after token issuance, changed
roles, deleted/nonexistent accounts, invalid/absent subjects, wrong roles,
missing/malformed/expired tokens, directory envelope/ordering and detail parity.
It compiles but has NOT RUN because isolated database infrastructure was unavailable.

One existing Omm-authored test fixture in `AdminHelperApiIntegrationTest`
now creates an actual ACTIVE account for its JWT subject instead of using
`test-user`. All assertions remain intact. Other existing tests were unchanged.

## Kuna branch compatibility

Fetched tip: `edc2b63ea9dc5da6e77a58a2f7712dfbcd71d3eb` on
`origin/feat/helper-rejected-auth-and-hardening`.
The fetched branch contains five commits, 36 changed files, 2,074 additions
and 293 deletions relative to the baseline. Its commits are not in this branch.

GitHub CLI was unavailable. GitHub connector PR requests returned 404, and
noninteractive Git credential lookup could not supply API authentication.
The actual OPEN/CLOSED PR state, recent Customer PR metadata and GitHub checks
were therefore NOT VERIFIED. Git ancestry establishes that the fetched Kuna
tip is not merged into the inspected main.

The final fetch also discovered `origin/fix/admin-customer-update-postgresql`
at `fa18f74df12d0edc891f1cd9ae5f596d1b58c835` (one commit, eight changed files).
It includes Customer profile/enum fixes and changes to shared User/repository
files. That branch was inspected but was not combined, copied or modified.
Its PR state and runtime compatibility remain unverified. Main stayed at the
recorded baseline throughout this task.

Review findings:

- Login and token issuance/refresh add REJECTED to the allowed Helper approval
  states while retaining ACTIVE account checks and suspension restrictions.
  User summaries continue to expose `approvalStatus`.
- The existing KYC actor permits ACTIVE REJECTED Helpers. Editable application
  state, ownership, version/submission and document integrity safeguards remain
  compatible. No KYC implementation rewrite is required.
- `SecurityConfig` adds error writers; it does not add a current database Admin
  check to Helper directory reads. H-SEC-001 is not resolved by that diff.
- `HelperApiSecurity(ObjectMapper)` retains its constructor contract and delegates
  to the new shared writer. The selected Helper WebSocket and CORS tests pass
  against the combined source.
- Non-production CORS defaults and forwarded-header configuration change in
  Kuna's branch. Exact-origin validation and the WebSocket origin exclusion
  remain. No such configuration change is included here.
- Payment changes include gateway transaction boundaries, timeouts/constructor
  selection, zero-value handling, webhook headers and verification ownership.
  Helper completion/billing and ledger reporting implementations were not
  altered here. Full payment/booking/earnings runtime compatibility is NOT VERIFIED.
- Kuna's `RejectedHelperAuthIntegrationTest` contains an existing disabled
  hand-off scenario asserting broader rejected-Helper restrictions. It was
  neither changed nor enabled here; that proposed policy remains unresolved.

A temporary detached worktree combined this branch's code with the fetched
Kuna tip using a noncommitted merge. There were no merge conflicts. All combined
production and test sources compiled. No temporary integration commit was
created. The merge was aborted and only that temporary worktree was removed.

## Authorization and policy boundaries

Current source requires full eligibility for going online, GPS updates,
matching and accepting a new booking. Eligibility rechecks current database
account/approval, KYC application and document integrity; new acceptance also
requires current online/fresh Redis location, category and reservation checks.

ACTIVE PENDING_APPROVAL and REJECTED Helpers retain KYC/profile access, historical
reporting and some already-owned workflow operations. Availability-window writes,
offer visibility/decline, existing-booking continuation and overtime need an
explicit policy decision. No new blanket APPROVED-only actor restriction was
introduced. The approved cancellation behavior and tests are preserved.

Existing Redis presence cannot by itself bypass current operational eligibility.
The 120-second default lease, 60-second GPS freshness, atomic Lua operations,
timestamp ordering and fail-closed mutation behavior were preserved. Physical
presence deletion or idle socket closure was not established as a required fix.
WebSocket, consumer and push delivery retain current recipient authorization.

## Performance

No benchmark was safe: the existing PostgreSQL, Redis and RabbitMQ containers
were stopped, and the dedicated test database/Redis isolation could not be
verified. Median, p95, EXPLAIN results and before/after improvements are NOT VERIFIED.

`HelperNearbyService` remains unchanged. Its candidate-wide checks and final
sorting imply an eligible/in-radius model of approximately `1 + 5N` SQL calls,
`N` Redis reads and up to `4N` document integrity operations. This is a source
estimate, not measured latency. The stored spatial index cannot accelerate the
per-candidate query built from Redis coordinates. No unsafe cache, early limit,
stale coordinate substitution or integrity-check removal was introduced.

## Actual local verification

Offline Java 21/Maven verification used existing cached dependencies. No
database-backed suites were started against an unverified/default database.

| Candidate/run | Tests | Failures | Errors | Skipped | Exit |
| --- | ---: | ---: | ---: | ---: | ---: |
| Initial focused Helper boundary/controller/directory tests | 15 | 0 | 0 | 0 | 0 |
| Independent branch: those suites plus WebSocket/CORS | 74 | 0 | 0 | 0 | 0 |
| Temporary combined candidate: same suites plus auth/token/split unit tests | 99 | 0 | 0 | 0 | 0 |

These represent 188 executions with overlapping tests, not 188 distinct tests.
The last two runs cover 99 distinct selected cases across their union.
Independent suite counts: controller 2, current-account boundary 9, directory 4,
WebSocket 14, CORS 45. Combined adds Helper auth 13, user tokens 7 and payment
split 5. Existing/new database integration sources compiled but were not executed.

Logs are local artifacts outside Git under `D:/Quess-Projects/outputs/`:
`helper-hardening-focused.log`, `helper-hardening-independent.log`, and
`helper-hardening-pr19-compatibility.log`.

Full `clean verify`, database-backed Admin/KYC/auth/payment/Customer/Helper
suites, real Redis/RabbitMQ tests, matching benchmarks and end-to-end rejected
correction remain BLOCKED, not passed. No failure-ignoring flags, test disabling,
CI changes or integration-test exclusion configuration were added.

## Publication gate

Do not push this candidate until the existing dedicated test database, reserved
Redis database 15, isolated broker topology and KYC storage are verified and
complete verification succeeds on both the independent and combined candidates.
Use the existing guarded Helper runner with the verified database URL and
`-Clean -Verify`; do not fall back to the development database.

No push, PR creation or GitHub CI run was performed. Existing stopped containers
were not started, restarted or modified. No database, network, volume, migration
or infrastructure change was performed. Three meaningful commits cover the fix,
real-database regression specification and this evidence; no artificial commits
were created to reach a numerical target.
