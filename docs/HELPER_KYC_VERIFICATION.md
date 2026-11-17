# Helper KYC implementation and verification record

Date: 16 November 2026 (Asia/Calcutta).
Branch: `feature/helper-kyc-backend`.
Baseline: `cf23bfe1a5b94607818c047344142c9b9c226e4c`.
API contract: **PROVISIONAL — Pooja K Yadav approval required before frontend handoff**.

## Delivered behavior

Established helper identity -> incomplete personal draft -> active work categories -> four private
image slots -> validated submission -> ACTIVE ADMIN claims review -> manual approval/rejection ->
specific corrections/new rejected-document revision -> resubmission -> new review -> approved eligibility.

KYC ownership is resolved from the signed JWT subject, with live account/role checks.
Legal name is separate from helper display name. Phone is read-only and is not claimed OTP-verified.
Submission snapshots preserve personal information, categories and exact document revision IDs.
Review decisions, helper approval and audit history commit transactionally.
Approval preserves independent account/helper suspensions.
The existing Helper Management route/response contracts remain unchanged.

## Database changes

- V4__add_helper_kyc_workflow.sql: helper_kyc_applications, kyc_submissions, kyc_review_events,
  kyc_file_cleanup; additive kyc_documents metadata, revision, current/deletion/purge fields,
  constraints and indexes. Legacy document rows remain unchanged and outside new current slots.
- V5__add_mobile_kyc_categories.sql: adds only missing mobile categories; recognizes Home Cleaning
  as an existing Cleaning equivalent. Existing category rows and rates are preserved.
- V1–V3 unchanged. Public Flyway history was verified successful through V5 after normal API startup.

## Final automated verification

Command:

```powershell
powershell.exe -NoProfile -ExecutionPolicy Bypass -File scripts/test-kyc.ps1 -Offline -Package
```

**BUILD SUCCESS — 164 tests, 0 failures, 0 errors, 0 skipped.**

Evidence: ignored local log `target/kyc_test_63c64197e61645bd9d65908a2ad46c9f.log`
and Maven Surefire reports under target/surefire-reports.

Coverage includes existing Admin authentication, Helper Management and Customer Management tests,
new KYC HTTP/security/workflow tests, concurrent decisions/uploads, filesystem/database failure
recovery, private-path/upload validation and V3-to-V5 migration upgrade with legacy evidence.

The separate customer-focused command ran:
`-Tests AdminCustomerPostgresIntegrationTest,AdminCustomerServiceTest,AdminCustomerControllerSecurityTest`.
Result: **12 tests, 0 failures/errors/skips**.
Evidence: `target/kyc_test_84f94f41eae945089b3c0e8d30c8ee90.log`.

## Local API and Postman-script verification

The existing API service was rebuilt and recreated after reporting the action.
Existing db, redis and rabbitmq containers/ports/credentials/volumes were preserved.
Their creation dates remained unchanged; all three were healthy.
API health returned HTTP 200 with status UP.

The opt-in test-source Postman fixture exporter was executed successfully (1 test) and generated
short-lived, distinct synthetic HELPER/ADMIN tokens and a synthetic PNG under ignored target/postman.
It is excluded from normal Surefire discovery and is absent from the packaged application JAR.

Command:

```powershell
node scripts/verify-kyc-postman.cjs
```

**PASS — 35 real HTTP requests, 68 assertions.**
Evidence: ignored local `target/kyc-live-verification.json`.

This dependency-free Node harness executes the collection's pre-request/test scripts against the
real running API. It is not a claim that the Postman GUI or mobile/Admin frontend was exercised.
It verifies:
- four uploads and private retrieval;
- submission, Admin claim/rejection and rejection reasons;
- rejected-file replacement, retained accepted documents, resubmission and final approval;
- preserved review history and unchanged Helper Management detail;
- expected 401/403/409 responses;
- actual servlet oversized upload -> 413 and wrong upload Content-Type -> 415;
- existing Helper Directory -> 200;
- Customer listing -> 200 after its separate compatibility fix;
- a prior application's metadata and hashed document bytes remained retrievable after API recreation.

The harness's optional persistence check uses the local target/postman/previous-helper-id.txt
containing only a synthetic fixture ID. No token or document contents are printed.

The live happy path leaves its fixture APPROVED. Generate fresh fixtures before rerunning the
happy path in Postman. Tokens expire after 15 minutes. Never share generated private environments.

## Customer Management — separately approved fix

Local commit `f0c2739`:
`fix(customer): resolve Instant to OffsetDateTime projection mismatch`.

Changed:
- CustomerSummaryProjection: reads native PostgreSQL timestamp as Instant.
- AdminCustomerService: converts that Instant to UTC OffsetDateTime.
- AdminCustomerServiceTest: adjusts mocked projection timestamp.
- AdminCustomerPostgresIntegrationTest: real native projection + HTTP regression with non-UTC input.
- CUSTOMER_MANAGEMENT_INTEGRATION_FINDING.md: diagnosis and narrow fix record.

The existing registeredAt response property/type, routes, filters, mutations and authorization
remain intact. The observed live HTTP 500 was separately diagnosed; the fixed live listing
returned 200. No unrelated customer functionality was changed.

## Artifact and repository checks

- Postman collection/environment JSON parsed successfully (31 collection requests; optional Admin MFA
  requests are interactive and were not faked).
- Committed token/password/challenge/TOTP environment fields are blank.
- Test-only token fixtures are absent from the packaged JAR.
- Uploaded files and generated private environments match Git ignore rules.
- Uploaded files are excluded from Docker build context.
- git diff --check passed.
- No source restructuring, S3 SDK, fake production OTP/token route, push, merge or remote PR was performed.
- The initial disposable-stack test configuration was removed in commit 79e3070; the final runner
  reuses only the existing Compose services and creates isolated test schemas, not containers.
- Isolated test schemas and tester-owned synthetic demo records are retained for review.
  No existing database volumes were removed or reset.

## Remaining integration and approval dependencies

1. Pooja's approval of the provisional API contract before frontend handoff.
2. Real helper OTP/onboarding and verified-phone evidence from the authentication owner.
3. Mobile/Admin frontend integration, including authenticated binary fetch and agreed CORS/proxy setup.
4. Actual availability/dispatch/assignment/acceptance boundary integration with HelperEligibilityService;
   no dispatch implementation exists in this checkout.
5. Real-document consent/masking/alternative-ID/retention/erasure/backup/security approval.
6. Original mobile/MVP PDFs reconciliation; PDF/HEIC and minimum-age policy remain unresolved.
7. CI/remote/deployment state is not claimed verified. No Git push or PR creation was performed.

Implementation is locally verified, not certified production-ready.
