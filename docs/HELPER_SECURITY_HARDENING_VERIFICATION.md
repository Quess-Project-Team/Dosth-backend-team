# Helper security and matching verification - 4 December 2026

## Baseline and protected scope

Branch: fix/helper-backend-security-performance-hardening.
Main baseline: aed5226b110582ecc23751d327ed310650741c12.
Continuation baseline: a91313c570bbdf56eda7a74c870ca711191ca226.
The original three commits, existing branches and unpublished 7913bc7 were preserved.

Only three production classes change: AdminHelperController, HelperManagementService
and HelperNearbyService. Authentication, payment, Customer, shared entities/repositories,
CI, dependencies, migrations, frontend and mobile implementations are unchanged here.

## H-SEC-001

GET /api/v1/admin/helpers and GET /api/v1/admin/helpers/{id} invoke the existing
current-Admin guard before directory queries or target-ID parsing. It requires a
positive numeric subject, an existing database account, current ADMIN role and ACTIVE
status. The guard is public/read-only transactional for reuse; existing mutations
retain the same authorization mechanism.

Real signed-JWT/database tests cover ACTIVE access, suspension/deactivation after token
issuance, role changes, deleted/nonexistent accounts, invalid/absent subjects, wrong
roles and missing/malformed/expired authentication. Envelope, ordering and detail
compatibility remain. The directory is currently unpaginated; no new filter or
pagination contract is introduced.

Service denials retain the existing 403 ResponseStatusException convention
(REQUEST_FAILED in the shared handler). Filter-chain errors keep their own conventions.
Authorized payloads, mutation behavior, audit logging and deactivation rules are unchanged.

## PERF-001 and measured comparison

The matcher previously performed spatial and reputation queries per eligible online
candidate. It now evaluates fresh Redis coordinates and reputation in parameterized
batches of at most 250 positions. This bounds statement size, not the population:
all positions are evaluated before final distance/rating/acceptance/ID ordering and limit.

Database eligibility and its shared locks, all document integrity checks, Redis
freshness, active categories, radius and reservation/acceptance safeguards remain.
Persisted coordinates do not replace Redis positions. No migration, dependency or
cross-request authorization cache was added.

The harness uses real PostGIS, Redis and normalized synthetic PNG files. JDBC
instrumentation counts prepared statements; delegating spies count real presence
reads and document opens. No integration result is mocked. Samples follow warm-up.

| Candidates / samples | Version | SQL | Redis | Document opens | Median ms | Observed p95 ms | Two-worker wall ms |
| --- | --- | ---: | ---: | ---: | ---: | ---: | ---: |
| 100 / 7 | Original | 501 | 100 | 400 | 1295.152 | 1503.860 | 1288.967 |
| 100 / 7 | Batched | 302 | 100 | 400 | 998.474 | 1093.692 | 1022.564 |
| 1000 / 5 | Original | 5001 | 1000 | 4000 | 32507.846 | 33271.828 | 12469.566 |
| 1000 / 5 | Batched | 3005 | 1000 | 4000 | 9369.884 | 9607.603 | 10369.638 |

SQL calls fell approximately 40%; observed medians fell approximately 23% and 71%.
These small local instrumented samples are subject to cache/GC/scheduling effects.
They are not production latency/capacity guarantees. Baseline launcher commands
reported a JAVA_TOOL_OPTIONS stderr warning after successful Maven executions;
Maven logs and Surefire confirmed both benchmark tests passed. Later runs used
process-local MAVEN_ARGS and returned exit 0 normally.

Both versions used equivalent data and benchmark-only 600-second presence/300-second
location windows. Production defaults remain 120/60 seconds. Ten-thousand-candidate
load was not run. Per-candidate eligibility, Redis and file I/O remain capacity concerns.

Tests preserve ranking and concurrent results and exercise rejected/suspended
accounts, rejected KYC, missing document content, offline/stale presence, exclusions
and moved Redis coordinates. A SQL budget assertion retains all four document opens
per eligible candidate. Read-only EXPLAIN showed ordinary candidate identity/approval
indexes, not a spatial index solving the Redis-coordinate calculation. No spatial
index improvement is claimed.

## Existing Omm-owned fixture corrections

The initial complete run had 601 tests, one failure, zero errors/skips. The unchanged
KycFailureRecoveryIntegrationTest assumed its application-clock scheduled entry was
already due on the database clock. Focused rerun passed unchanged. The fixture now
makes only its own queue entry due using PostgreSQL time and asserts that precondition.
Every original retry-count, tombstone and metadata assertion remains.

AdminHelperApiIntegrationTest now creates a real ACTIVE account instead of using
the nonnumeric test-user JWT subject. No other existing tests, assertions, shared
test infrastructure or CI configuration were changed.

## Verified resource isolation

Existing PostgreSQL/PostGIS, Redis and RabbitMQ containers were healthy. The existing
API container remained stopped. No containers, networks or volumes were created,
recreated, restarted or deleted by this continuation.

Dedicated database: dosth_helper_mobile_test_20261118_b90f; PostGIS 3.6.4 and btree_gist
installed; no other database sessions at initial verification. Redis database 15 was
empty/reserved with no application clients. RabbitMQ had no application connections
or queues.

The actual CI workflow, pom and guarded Helper runner were inspected. The runner
redirects the default datasource to the named dedicated database, selects Redis 15,
uses per-run target KYC storage, defers cleanup schedulers and uses mock payments/test
secrets. Workflow/benchmark suites use unique schemas, Redis prefixes and storage.
Messaging topology uses unique dosth.helper-mobile.test_* names and guarded cleanup.
Synthetic migrations and data remained in the dedicated test database. Development
and production records were not modified.

## Complete regression verification

Source candidate: f8395c1; documentation-only commits may follow.

| Candidate | Suites | Total | Passed | Failures | Errors | Skipped | Maven clean verify |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | --- |
| Independent PR branch | 79 | 603 | 603 | 0 | 0 | 0 | SUCCESS, exit 0 |
| Combined Helper + Kuna + Shiva + temporary probe | 84 | 631 | 630 | 0 | 0 | 1 existing | SUCCESS, exit 0 |

All existing suites were enabled, including authentication, Admin management, KYC,
Customer/Helper Mobile, payments, migrations, Redis, RabbitMQ, WebSocket and REST CORS.
No ignore-failure or skip-test flags were used. The targeted real-database Admin
authorization/CRUD run also passed 31 tests with zero failures, errors or skips.

The combined skip is Kuna's pre-existing
RejectedHelperAuthIntegrationTest.rejectedHelperOperationalEndpointsGapHandOff.
It was not modified or newly disabled here. There are no new skips.

## Combined dependency verification

Kuna tip: edc2b63ea9dc5da6e77a58a2f7712dfbcd71d3eb.
Shiva tip: fa18f74df12d0edc891f1cd9ae5f596d1b58c835.
Neither is merged into the inspected main or included in this actual PR branch.
Their exact changes combined without conflicts in a temporary detached worktree.

A temporary integration-only test, outside this PR, passed real HTTP registration
and login, actual token decoding, KYC submission/rejection, REJECTED login, refresh
rotation with REJECTED approvalStatus, KYC retrieval, online denial, rejected-document
revision replacement, HTTP resubmission #2, updated PENDING_APPROVAL status, logout
and rejection of the revoked refresh token. Existing suites verified combined
payment/booking and Customer behavior.

The first combined run hit Git's ownership check in the temporary worktree, preventing
pinned migration lookup (71 context errors; no assertion failures). Exact process-local
safe.directory trust restored access. Complete rerun passed. No global Git configuration,
other developer test or pinned migration was changed.

## Policy and remote verification

Availability preparation, offer visibility/decline, existing booking continuation,
overtime and historical financial access still need agreed policy. No blanket
APPROVED-only actor restriction or cancellation-policy change was introduced.
Current Redis eligibility and event-recipient checks remain; no required presence
or WebSocket redesign was established.

GitHub connector/public API metadata returned 404. GitHub CLI/noninteractive API
authentication were unavailable. The browser access host was unavailable and the
existing GitHub window could not be captured while minimized. Remote publication,
PR state and required GitHub CI checks must be verified separately; local success
does not establish remote CI success.
