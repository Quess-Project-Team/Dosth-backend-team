# Helper KYC local operations — PROVISIONAL

## Scope and gates

Implemented: private local document storage, personal drafts, categories, submission snapshots,
manual review, rejection/correction/resubmission, secure REST APIs, audit history and eligibility.
Contract approval by Pooja K Yadav is still required before frontend handoff.
The original mobile/MVP PDFs were unavailable; reconcile them before handoff.
No frontend was modified, no S3 dependency was added, and no dispatch engine was created.

The mobile OTP service and verified-phone evidence remain the authentication owner's dependency.
The existing JWT checks were not relaxed. No public token mint or fake OTP endpoint exists.
A helper account and helper profile must already exist.

Aadhaar consent, masking (including the ID visible in a selfie), alternative IDs, approved
verification procedure, retention/erasure and backup policy require legal/security approval
before real identity documents are collected. Manual approval is not UIDAI authentication.
Use synthetic data only for development. PDF/HEIC and minimum-age policy remain contract decisions.

## Existing Docker services only

Use the existing `compose.yaml`, services `db`, `redis`, `rabbitmq`, `api`, ports and credentials.
No separate Compose stack is part of the final implementation.

Only these additions are needed in the API service:
- `DOSTH_KYC_UPLOAD_DIR=/app/uploads/kyc`
- bind mount `./uploads/kyc:/app/uploads/kyc`

The database, Redis and RabbitMQ named volumes are unchanged.
Do not run `docker compose down -v` or delete/reset existing volumes.
Report a required API rebuild/recreation before performing it; do not restart running infrastructure
as part of KYC verification. Use `docker compose start db redis rabbitmq` only when the existing
containers are stopped and the action has been reported. Do not create replacement infrastructure.

After an authorized source/configuration update:

```powershell
.\scripts\start-dev.ps1 -ApiOnly
.\scripts\check-dev.ps1
curl.exe -i http://localhost:8080/actuator/health
```

The API-only script supplies the ignored `.env` values, securely prompts for Maps when needed, and uses Compose `--no-deps`. Existing-project adoption and workflow recovery still require the explicit review described in [LOCAL_DEVELOPMENT_SETUP.md](LOCAL_DEVELOPMENT_SETUP.md).

Normal API startup applies the additive migrations. Existing public Flyway V1–V3 remain unchanged.
V4 adds the application/document/history/cleanup schema. V5 adds missing mobile categories while
preserving existing categories and rates.

## Storage configuration

Host development default: absolute canonical resolution of `uploads/kyc` relative to the process
working directory. Run from the repository root. Docker uses the absolute path above.

| Environment variable | Default | Meaning |
|---|---|---|
| DOSTH_KYC_UPLOAD_DIR | uploads/kyc | Private root |
| DOSTH_KYC_MAX_FILE_BYTES | 5242880 | Input and normalized file limit; implementation caps configuration at 20 MiB |
| DOSTH_KYC_MAX_REQUEST_SIZE | 6MB | Servlet multipart request limit, including overhead |
| DOSTH_KYC_MAX_PIXELS | 20000000 | Image dimensions/resource limit |
| DOSTH_KYC_RETIRED_RETENTION_DAYS | 30 | Development retention of submitted replaced/deleted revisions |

`kyc.storage.allowed-media-types` defaults to image/jpeg,image/png. Restricting this list is
supported; adding a string does not add PDF/HEIC decoding support.
If increasing the byte limit, increase the request limit consistently.
The multipart spool lives under the same private root in `.multipart`.

Logical layout:

```text
uploads/kyc/
  .multipart/
  helpers/{helper-id}/
    government-id-front/{opaque-id}.png
    government-id-back/{opaque-id}.jpg
    address-proof/{opaque-id}.png
    selfie-with-id/{opaque-id}.png
```

Directories are created automatically. New private directories and files receive owner-only
POSIX permissions or an owner ACL on Windows. Startup fails if private storage cannot be initialized.
Use a private local filesystem: do not configure a public/shared/static/web directory.
Symlink/reparse escapes, drive/UNC keys and traversal are rejected. Client filenames never determine paths.
Both uploads and multipart spool are excluded from Git and Docker build context.

Files are normalized and hashed; document retrieval checks byte size and SHA-256 before returning bytes.
Responses contain metadata and generated download names, never physical keys or paths.
Downloads are attachments with no-store and nosniff.
An image-format check is not identity/authenticity verification, malware certification or official KYC authentication.

## Failure recovery and retention

A durable `kyc_file_cleanup` reservation commits before a new file is written.
The file is written under a new unique key; metadata and removal of that reservation commit together.
If metadata persistence/commit fails, a rollback callback deletes the file; the journal remains as a
fallback if cleanup fails. Reservations become eligible for retry after one hour.

Draft-only retired/deleted files are queued for immediate cleanup.
Previously submitted retired/deleted revisions are queued after the configured retention period.
A scheduler processes up to 100 due entries every minute, with database row locking and idempotent deletion.
Failed deletions are retried after one hour. Current referenced files are never purged by cleanup.
Document metadata/tombstones and review/submission history are retained when bytes are purged.
The current active document is retained while required by the application.

The 30-day value is a DEVELOPMENT default, not an approved statutory retention period.
Account-wide personal-data/history erasure and long-term retention require an approved policy and
a separate controlled process. Do not equate soft document deletion with complete personal-data erasure.

Backup PostgreSQL and the bind-mounted directory together at a consistent recovery point.
A database-only backup cannot restore document bytes. Keep backups private and encrypted with
restricted access, retention and tested restore procedures.
The local directory is tied to the host; multiple replicas require shared, reviewed storage design.
Container recreation preserves bytes through the bind mount; deleting the host directory does not.

## Safe automated verification

`scripts/test-kyc.ps1` does not create/start/stop/remove containers.
It requires existing db, redis and rabbitmq services already running.
It reads their existing configuration without printing credentials, then creates a random
`kyc_test_<uuid>` schema inside the existing DOSTH database.
JDBC search_path, Flyway and Hibernate are restricted to that schema (public is available for PostGIS).
Business tables and their Flyway history remain untouched by these tests.
An unused Redis logical database is selected; no Redis flush is performed.
Test keys are explicitly removed by the existing tests.
Synthetic files are under ignored `target/kyc-test-storage/<schema>`.

Schemas are retained for inspection, including a separate generated schema for the V3-upgrade test.
The runner never automatically drops schemas or business data. Clean up only identified test schemas
through a separately reviewed database maintenance action.

```powershell
powershell.exe -NoProfile -ExecutionPolicy Bypass -File scripts/test-kyc.ps1 -Offline -Package
```

Offline mode uses cached dependencies. Omit -Offline when approved dependency downloads are required.
The execution-policy option applies only to this process.
Use `-Tests KycApiIntegrationTest` for a focused run.
Logs and Surefire output are generated under ignored target/.
Do not run the full suite directly against a shared business schema: existing legacy auth tests
perform fixture deletes by specific user IDs.
The opt-in Postman fixture utility is excluded from normal Surefire discovery.

## Postman local fixture utility

For real integration, use the authentication owner's legitimate helper access JWT and the existing
Admin MFA flow documented in LOCAL_SETUP.md. A password-login challenge is not an access token.
The committed Postman environment has blank credentials and can be shared only after lead approval.

For synthetic LOCAL testing before helper OTP is ready, an explicitly opt-in utility exists
ONLY in `src/test/java/.../kyc/KycPostmanFixture.java`. It is not packaged into the application.
It requires the local localhost/127.0.0.1 DOSTH database and rejects production profiles.
It creates fresh synthetic helper/Admin users and a helper profile; it does not replace an
existing account, reset MFA, create a production OTP service or change credential behavior.

With the same JWT and TOTP startup environment as the local API:

```powershell
.\mvnw.cmd -B '-Dtest=KycPostmanFixture' '-Dkyc.postman.fixture=true' test
```

Outputs (ignored by Git):
- target/postman/DOSTH-KYC.local.postman_environment.json
- target/postman/DOSTH-Helper-KYC.local.postman_collection.json
- target/postman/synthetic-id.png

The private environment contains distinct 15-minute HELPER and ADMIN access tokens and fixture IDs.
It has owner-only file access. Never commit, send, screenshot or share it.
The generated local collection supplies the synthetic file path for multipart requests.
Token expiry requires a new fixture export or real authentication; there is no fake refresh service.
The live verification runner leaves its fixture APPROVED. Export fresh fixtures before replaying
the happy path. `node scripts/verify-kyc-postman.cjs` executes the collection scripts against the real
local API and checks management compatibility and upload parsing. It requires Node 18+ only.

Import the generated collection/environment into Postman, skip optional Admin MFA folder 0,
then run folders 1–4 in order. Folder 5 verifies expected failures.
Each fixture export creates fresh synthetic users; it does not erase earlier fixture records.
Remove only tester-owned synthetic records through an approved maintenance process.

The existing Helper Management routes remain unchanged. Browser frontends should use the team's
same-origin development proxy or coordinate CORS with the security owner; no broad CORS policy
was added. Frontend integration remains unverified.

## Eligibility integration

`HelperEligibilityService.check(helperId)` returns eligible/reasons after checking current
HELPER role, ACTIVE account, APPROVED helper, APPROVED application and four approved usable files.
An independently suspended helper fails eligibility. KYC approval does not reactivate accounts.
Call this service inside the future availability/dispatch/assignment/acceptance transaction so its
shared locks remain held until the assignment commits. KYC/deactivation use corresponding row locks.
No such runtime dispatch boundary exists in this checkout; integration remains pending.
Do not use a mobile badge or stale JWT claim as a substitute.
