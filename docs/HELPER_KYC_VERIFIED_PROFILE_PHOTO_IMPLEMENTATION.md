# Helper KYC Verified Profile Photo Implementation

## Executive summary

Implemented a fifth KYC document type, `PROFILE_PHOTO`, using the existing
private KYC upload, submission and Admin review workflow. When the existing
Admin decision approves an application containing this document, the backend
copies the sanitized portrait into the existing Helper profile-photo store and
updates the existing profile metadata in the same database transaction.

The implementation is backend-only. The Mobile and Admin Web repositories were
inspected as read-only references and were not modified. The photo-required
rollout setting defaults to `false` for compatibility. See the API handover for
the client contract and rollout sequence.

## Baseline and scope

- Repository: `Dosth-backend-team`
- Feature branch: `feat/helper-kyc-verified-profile-photo`
- Verified starting revision: `4d312826d8b61c82c9eaaccf497afaf4874e66ea`
- Schema before the implementation: Flyway V28
- Scope: backend source, backend tests, local backend documentation and the
  existing backend test-runner safety check
- Not included: Mobile/Admin source changes, commits, pushes, pull requests or
  production infrastructure changes

## Existing architecture findings

- Helper KYC is served under `/api/v1/helpers/me/kyc`; Admin review is served
  under `/api/v1/admin`.
- KYC evidence already uses `LocalKycDocumentStorage`, private generated keys,
  revision tracking, submission snapshots and authorized binary content routes.
- Helper profile pictures already use `ProfilePictureService`,
  `ProfileImageStorage`, the `helper_profiles.photo_*` columns and the
  `uploads/profile-pictures` root. The Helper profile-picture controller is
  read-only (`GET`); this implementation adds no independent edit endpoint.
- Helper profile JSON exposes `has_profile_picture` and
  `profile_picture_version`; customer Previous Helpers responses expose
  `profilePictureUrl` and `profilePictureVersion`.
- Booking eligibility requires the four existing KYC documents. A profile
  portrait is presentation data and is deliberately excluded from that rule.
- Previous Helpers and discovery derive public photo URLs from the existing
  profile metadata. KYC files have no public content endpoint.
- Compose already bind-mounts the KYC and profile-photo roots. This work reuses
  those roots and adds the photo-required environment setting.

## Business and technical design

### Document collection

`KycDocumentType.PROFILE_PHOTO` is accepted by the existing upload endpoint.
It is stored under the KYC root with the existing helper-scoped generated-key
pattern:

```text
uploads/kyc/helpers/{helperId}/profile-photo/{random-key}.png
```

The existing KYC upload validator checks actual PNG/JPEG bytes, decodeability,
size and image dimensions. For `PROFILE_PHOTO`, the existing profile image
validator applies its stricter 16-million-pixel limit, center-crops and resizes
to 512 by 512, then writes a clean PNG. This removes source metadata such as
EXIF before the portrait is saved. Only metadata, hash, generated object key
and document status are stored in PostgreSQL.

### Review and automatic promotion

Admin detail uses the existing response and now includes the fifth document in
the `documents` array. The existing document-content endpoint remains Admin
authorized and no-store. The decision validator accepts four-document legacy
submissions or the exact set of four/five documents in the submitted snapshot;
it rejects missing, duplicate, stale or extra document IDs.

For an approval with a portrait, the service opens the private KYC object,
validates/normalizes it through `ProfileImageValidator`, then calls the existing
profile-picture service. The profile storage creates a Helper-scoped key:

```text
uploads/profile-pictures/helpers/{helperId}/{random-key}.png
```

The existing `helper_profiles.photo_object_key`, `photo_media_type`,
`photo_size_bytes`, `photo_sha256` and `photo_updated_at` fields are updated in
the same database transaction as the KYC decision. The same hash is idempotent.
The previous profile file is deleted only after commit. A failed transaction
deletes the staged new profile file and retains the previous profile metadata
and file. The private KYC source remains governed by existing retention rules.

The public profile-picture endpoint reads only profile metadata, and only for
an active, approved Helper. A newly uploaded KYC photo is not written to that
profile metadata until the Admin approves the KYC application.

## Database migration

Added `V29__add_helper_kyc_profile_photo_document_type.sql`:

1. Adds `helper_kyc_applications.profile_photo_required BOOLEAN NOT NULL
   DEFAULT FALSE`. Existing applications are grandfathered.
2. Recreates `chk_current_kyc_metadata` with `PROFILE_PHOTO` in the allowed
   document-type set. The constraint remains validated.

No historical Flyway migration was modified. The Compose variable and Spring
property are `DOSTH_KYC_PROFILE_PHOTO_REQUIRED` and
`kyc.profile-photo.require-for-new-applications`; both default to `false`.
New application rows store the setting at creation. A rejected application
resubmitted while the setting is enabled must include a portrait.

## Compatibility and regression protection

- Existing applications retain `profile_photo_required=false`; they are not
  forced to upload a fifth document or repeat KYC.
- The Admin decision service still accepts a four-document snapshot for
  grandfathered applications.
- The profile photo is not added to Helper booking eligibility. The four
  existing approved, usable document types remain the eligibility set.
- Promotion occurs only on `APPROVED`; pending and rejected KYC portraits stay
  in private KYC storage.
- The existing Customer profile-picture flow is not changed.
- Previous Helpers and service discovery continue to map the same
  `helper_profiles.photo_*` data to the existing public URL/version fields.
- Helper nickname and category update routes are unchanged.
- The guarded test runner accepts Redis logical DBs 1 through 15 only after
  confirming the selected database is empty. It does not flush Redis. DB 15
  was checked empty before the full regression run and the focused matching
  rerun.

## Files changed

### Production code and configuration

- `src/main/resources/db/migration/V29__add_helper_kyc_profile_photo_document_type.sql`
  adds the application policy column and expands the current-document
  constraint.
- `src/main/java/com/dosth/backend/entity/KycDocumentType.java` adds
  `PROFILE_PHOTO` and exposes the four booking-required document types.
- `src/main/java/com/dosth/backend/entity/KycApplication.java` and
  `src/main/java/com/dosth/backend/repository/KycApplicationRepository.java`
  persist and read the per-application policy.
- `src/main/java/com/dosth/backend/repository/KycReviewRepository.java`
  reads the document IDs captured for the exact submitted snapshot.
- `src/main/java/com/dosth/backend/dto/KycDecisionRequest.java` accepts four
  or five document decisions while retaining strict request validation.
- `src/main/java/com/dosth/backend/service/KycDocumentService.java` validates,
  normalizes and stores profile photos in private KYC storage.
- `src/main/java/com/dosth/backend/service/KycSubmissionService.java` enforces
  the configured photo policy without changing legacy application policy.
- `src/main/java/com/dosth/backend/service/KycReviewService.java` verifies
  snapshot identity and promotes an approved portrait transactionally.
- `src/main/java/com/dosth/backend/service/ProfilePictureService.java` adds
  promotion through the existing local profile-photo storage and metadata.
- `src/main/java/com/dosth/backend/service/HelperEligibilityService.java`
  explicitly evaluates only the four booking-required KYC document types.
- `src/main/java/com/dosth/backend/validation/ProfileImageValidator.java` can
  validate trusted in-process KYC bytes using the same profile normalization.
- `src/main/java/com/dosth/backend/storage/LocalKycDocumentStorage.java`
  accepts the private `profile-photo` key segment.
- `src/main/java/com/dosth/backend/config/KycProfilePhotoProperties.java` and
  `src/main/resources/application.yml` bind the feature setting.
- `compose.yaml` passes the optional rollout setting to the API container.

### Tests and test runner

- `src/test/java/com/dosth/backend/kyc/KycProfilePhotoIntegrationTest.java`
  covers required upload, promotion on approval, legacy four-document approval,
  rejected-photo privacy/resubmission and failed-promotion rollback.
- `KycMigrationUpgradeTest`, `KycApiIntegrationTest`,
  `KycSubmissionValidationTest`, `KycWorkflowIntegrationTest`,
  `LocalKycDocumentStorageTest`, `ProfileImageValidatorTest`,
  `CustomerPreviousHelpersServiceTest` and related fixtures were updated for
  the fifth type and compatibility behavior.
- `scripts/test-helper-mobile.ps1` verifies the selected Redis logical DB
  (1 through 15) is empty and never flushes Redis. The runner isolates KYC and
  profile upload roots, pins the rollout flag to false, and restores the
  caller's environment.

## Verification

### Automated tests

- Focused KYC API and workflow integration run: **29 tests passed, 0 failed,
  0 errors, 0 skipped**. This included 15 KYC API tests, 5 profile-photo
  integration tests and 9 KYC workflow tests.
- The populated V28-to-V29 migration test passed and confirmed that existing
  Helper profile data, four current KYC documents and submission state remain
  intact while `PROFILE_PHOTO` becomes insertable.
- Complete guarded backend Maven verify: **1,133 tests, 5 failures, 2 errors,
  0 skipped**. Previous Helpers, Direct Booking eligibility, Booking
  Reassignment, dispatch and the focused Helper Eligibility suites passed.
- The one failure in HelperMatchingPerformanceIntegrationTest came from a
  test fixture using a four-document stride after the enum gained a fifth
  value. The fixture now uses the document-type count. Its affected test was
  rerun alone and passed with **1 test, 0 failures, 0 errors, 0 skipped**. The
  full suite was not restarted.
- The full-suite report still records the matching-fixture failure because
  the full suite was not restarted. After the focused fixture correction, six
  cases remain unresolved in three unchanged Catalog suites:
  `CatalogProcessInterruptionIntegrationTest` had one failure and one error,
  `CatalogTaskMediaIntegrationTest` had two failures, and
  `PromotionalBannerIntegrationTest` had one failure and one error. Five cases
  were affected by Catalog image storage returning HTTP 503 or raising
  `Catalog image storage is temporarily unavailable`. In the other failure,
  `killedWriterReleasesCrossProcessLockAndLeavesARecoverableUnreferencedBlob`
  expected zero but observed one. The storage failures were in
  `boundedScanAdvancesPastReferencedFilesRatherThanStarvingLaterOrphans`,
  `uploadReplaceAndIdempotentRemoval`, `rejectsWrongParent`,
  `mediaPreviewVersioningConditionalRequestsAndRevocation`, and
  `replacementRemovalAndOrphanRecoveryPreserveCurrentReferences`. Behavior
  against the baseline branch was not established, so these remain unresolved
  full-suite PR verification blockers.

### Local runtime checks

The local development database was at V28 before the API rebuild. The API-only
Docker build succeeded and Flyway applied V29. The main database records 29
successful migrations, 0 failed migrations, 0 invalid indexes and 0
unvalidated constraints. The V29 current-document check constraint is
validated.

Docker Compose recreated only the API container. PostgreSQL, Redis and
RabbitMQ remained healthy with the same container identities. API logs show
Spring Boot started normally, applied V29 in 0.071 seconds, and completed
startup in about 16 seconds. The first health command exited because its
PowerShell check treated the response body as bytes and did not decode the
status text. A follow-up check with Invoke-RestMethod returned HTTP 200 and
actuator status UP. The startup logs contain no V29, Spring Boot, environment,
storage-permission or dependency failure.

The recreated API retains bind mounts for /app/uploads/kyc and
/app/uploads/profile-pictures. The dedicated test database advanced from V22
to V29 during guarded verification. A current-user DPAPI-protected backup was
verified before the local development database migration. It contains custom
PostgreSQL archives for the main and dedicated test databases and the original
93-file uploads tree. A SHA-256 comparison verified all 93 original files are
unchanged. Two additional profile-picture files are present beyond that
snapshot. Both were preserved untouched and their origin was not established.

The passing legacy four-document approval integration test confirmed a Helper
without a KYC profile photo remains eligible after approval. No production
service or production database was touched.

## Known limitations and remaining dependencies

- Mobile and Admin source repositories remain unchanged. Mobile currently has
  four KYC document types and should add `PROFILE_PHOTO` plus the backend's
  `PENDING_APPROVAL` document status. Admin must expose and preview the new
  `documents[]` entry.
- The default flag is `false`; a deployment owner must coordinate client
  adoption before enabling the requirement for new applications.
- Image validation verifies format, decodeability, size and dimensions and
  strips metadata by re-encoding. It does not classify image contents; Admins
  must confirm that the submitted image is a dedicated portrait and not an ID
  or ID-holding selfie.
- No end-to-end Android or browser client journey is claimed by this backend
  change. Client credentials and deployed client changes were not part of the
  authorized scope.
- PostgreSQL and filesystem operations cannot commit atomically. The new
  profile file is written before metadata changes. If the transaction rolls
  back while the process is alive, transaction cleanup deletes the new file.
  A process crash in that interval can leave an unreferenced file. Old-file
  deletion runs after commit and a failed cleanup can leave an unreferenced
  old file. Profile metadata remains the publication gate and does not point
  to an uncommitted image. Storage reconciliation is still required for these
  crash or cleanup-failure cases.

## Deployment and recovery

Back up PostgreSQL and the KYC/profile upload roots together before applying
V29 to a populated environment. Keep the backup private and encrypted. Deploy
the V29-compatible backend with the requirement flag disabled, deploy Mobile
and Admin support, and enable the requirement only after client adoption.

Do not restore only the database or only the file tree. Restore both from the
same snapshot. After any `PROFILE_PHOTO` KYC records are accepted, avoid
rolling back to a backend binary that cannot deserialize that enum value.
Retain V29 and use a compatible backend until those records have been handled.
