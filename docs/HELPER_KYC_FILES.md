# Helper KYC changed files

Relative to baseline `cf23bfe`, on `feature/helper-kyc-backend`. Generated files, uploads and private fixture environments are excluded.

| Change | File | Purpose |
|---|---|---|
| Modified | `.dockerignore` | Exclude uploads and local environment files from image context |
| Modified | `.gitignore` | Exclude private uploads from Git |
| Modified | `compose.yaml` | Existing API service private bind mount and storage root |
| New | `docs/CUSTOMER_MANAGEMENT_INTEGRATION_FINDING.md` | Separate diagnosis, approved fix and regression recommendation |
| New | `docs/HELPER_KYC_API.md` | Full provisional helper/Admin API specification |
| New | `docs/HELPER_KYC_FILES.md` | Complete changed-file inventory |
| New | `docs/HELPER_KYC_OPERATIONS.md` | Existing Docker, storage, backup, retention and Postman instructions |
| New | `docs/HELPER_KYC_VERIFICATION.md` | Actual tests, runtime evidence and remaining dependencies |
| New | `docs/postman/DOSTH-Helper-KYC.postman_collection.json` | Provisional Postman requests, pre-request scripts and assertions |
| New | `docs/postman/DOSTH-KYC.local.postman_environment.json` | Shareable environment template with blank secret fields |
| New | `scripts/test-kyc.ps1` | Reuse existing services with isolated schemas and test storage |
| New | `scripts/verify-kyc-postman.cjs` | Execute collection scripts and real HTTP/security/persistence checks |
| New | `src/main/java/com/dosth/backend/Controller/AdminKycController.java` | Provisional secured helper/Admin REST controller |
| New | `src/main/java/com/dosth/backend/Controller/HelperKycController.java` | Provisional secured helper/Admin REST controller |
| New | `src/main/java/com/dosth/backend/common/exception/KycException.java` | Safe structured KYC and multipart errors without sensitive values |
| New | `src/main/java/com/dosth/backend/common/exception/KycExceptionHandler.java` | Safe structured KYC and multipart errors without sensitive values |
| New | `src/main/java/com/dosth/backend/common/exception/KycMultipartExceptionHandler.java` | Safe structured KYC and multipart errors without sensitive values |
| New | `src/main/java/com/dosth/backend/config/KycMaintenanceConfiguration.java` | KYC configuration binding or durable-cleanup scheduling |
| New | `src/main/java/com/dosth/backend/config/KycStorageProperties.java` | KYC configuration binding or durable-cleanup scheduling |
| Modified | `src/main/java/com/dosth/backend/config/SecurityConfig.java` | Require HELPER authority for KYC routes without changing JWT validation |
| Modified | `src/main/java/com/dosth/backend/dto/CustomerSummaryProjection.java` | Read the native customer timestamp as Instant |
| New | `src/main/java/com/dosth/backend/dto/KycApplicationResponse.java` | Explicit KYC request parsing or safe response contract |
| New | `src/main/java/com/dosth/backend/dto/KycCategoriesResponse.java` | Explicit KYC request parsing or safe response contract |
| New | `src/main/java/com/dosth/backend/dto/KycCategorySelectionRequest.java` | Explicit KYC request parsing or safe response contract |
| New | `src/main/java/com/dosth/backend/dto/KycDecisionRequest.java` | Explicit KYC request parsing or safe response contract |
| New | `src/main/java/com/dosth/backend/dto/KycDocumentResponse.java` | Explicit KYC request parsing or safe response contract |
| New | `src/main/java/com/dosth/backend/dto/KycDraftPatchRequest.java` | Explicit KYC request parsing or safe response contract |
| New | `src/main/java/com/dosth/backend/dto/KycHistoryResponse.java` | Explicit KYC request parsing or safe response contract |
| New | `src/main/java/com/dosth/backend/dto/KycQueueItemResponse.java` | Explicit KYC request parsing or safe response contract |
| New | `src/main/java/com/dosth/backend/dto/KycQueueResponse.java` | Explicit KYC request parsing or safe response contract |
| New | `src/main/java/com/dosth/backend/dto/KycRequestParser.java` | Explicit KYC request parsing or safe response contract |
| New | `src/main/java/com/dosth/backend/dto/KycReviewRequest.java` | Explicit KYC request parsing or safe response contract |
| New | `src/main/java/com/dosth/backend/dto/KycVersionRequest.java` | Explicit KYC request parsing or safe response contract |
| New | `src/main/java/com/dosth/backend/entity/KycApplication.java` | Private persistence record or lifecycle/document enum |
| New | `src/main/java/com/dosth/backend/entity/KycApplicationStatus.java` | Private persistence record or lifecycle/document enum |
| New | `src/main/java/com/dosth/backend/entity/KycDocument.java` | Private persistence record or lifecycle/document enum |
| New | `src/main/java/com/dosth/backend/entity/KycDocumentStatus.java` | Private persistence record or lifecycle/document enum |
| New | `src/main/java/com/dosth/backend/entity/KycDocumentType.java` | Private persistence record or lifecycle/document enum |
| New | `src/main/java/com/dosth/backend/repository/HelperCategoryRepository.java` | Parameterized PostgreSQL persistence, snapshots and locking |
| New | `src/main/java/com/dosth/backend/repository/KycApplicationRepository.java` | Parameterized PostgreSQL persistence, snapshots and locking |
| New | `src/main/java/com/dosth/backend/repository/KycDocumentRepository.java` | Parameterized PostgreSQL persistence, snapshots and locking |
| New | `src/main/java/com/dosth/backend/repository/KycFileCleanupRepository.java` | Parameterized PostgreSQL persistence, snapshots and locking |
| New | `src/main/java/com/dosth/backend/repository/KycReviewRepository.java` | Parameterized PostgreSQL persistence, snapshots and locking |
| Modified | `src/main/java/com/dosth/backend/service/AdminCustomerService.java` | Convert the projected Instant to UTC OffsetDateTime |
| New | `src/main/java/com/dosth/backend/service/HelperEligibilityService.java` | KYC identity, drafts, documents, submission, review, cleanup or eligibility |
| New | `src/main/java/com/dosth/backend/service/KycActorService.java` | KYC identity, drafts, documents, submission, review, cleanup or eligibility |
| New | `src/main/java/com/dosth/backend/service/KycApplicationService.java` | KYC identity, drafts, documents, submission, review, cleanup or eligibility |
| New | `src/main/java/com/dosth/backend/service/KycDocumentService.java` | KYC identity, drafts, documents, submission, review, cleanup or eligibility |
| New | `src/main/java/com/dosth/backend/service/KycFileCleanupService.java` | KYC identity, drafts, documents, submission, review, cleanup or eligibility |
| New | `src/main/java/com/dosth/backend/service/KycReviewService.java` | KYC identity, drafts, documents, submission, review, cleanup or eligibility |
| New | `src/main/java/com/dosth/backend/service/KycSubmissionService.java` | KYC identity, drafts, documents, submission, review, cleanup or eligibility |
| New | `src/main/java/com/dosth/backend/storage/LocalKycDocumentStorage.java` | Canonical private files, owner permissions, traversal and integrity protection |
| New | `src/main/java/com/dosth/backend/validation/KycPersonalValidator.java` | Field-level personal or bounded image-content validation |
| New | `src/main/java/com/dosth/backend/validation/KycUploadValidator.java` | Field-level personal or bounded image-content validation |
| Modified | `src/main/resources/application.yml` | Multipart limits, private spool and local storage settings |
| New | `src/main/resources/db/migration/V4__add_helper_kyc_workflow.sql` | Add applications, snapshots, reviews, cleanup and document metadata |
| New | `src/main/resources/db/migration/V5__add_mobile_kyc_categories.sql` | Add only missing equivalent-aware mobile categories |
| New | `src/test/java/com/dosth/backend/admin/AdminCustomerPostgresIntegrationTest.java` | Real PostgreSQL customer listing/UTC response regression |
| Modified | `src/test/java/com/dosth/backend/admin/AdminCustomerServiceTest.java` | Update the customer projection mock |
| New | `src/test/java/com/dosth/backend/kyc/KycApiIntegrationTest.java` | Synthetic automated KYC workflow, security, storage or migration tests |
| New | `src/test/java/com/dosth/backend/kyc/KycConcurrencyIntegrationTest.java` | Synthetic automated KYC workflow, security, storage or migration tests |
| New | `src/test/java/com/dosth/backend/kyc/KycDraftIntegrationTest.java` | Synthetic automated KYC workflow, security, storage or migration tests |
| New | `src/test/java/com/dosth/backend/kyc/KycFailureRecoveryIntegrationTest.java` | Synthetic automated KYC workflow, security, storage or migration tests |
| New | `src/test/java/com/dosth/backend/kyc/KycFixtures.java` | Synthetic identities and authenticated test principals |
| New | `src/test/java/com/dosth/backend/kyc/KycMigrationUpgradeTest.java` | Synthetic automated KYC workflow, security, storage or migration tests |
| New | `src/test/java/com/dosth/backend/kyc/KycPersistenceIntegrationTest.java` | Synthetic automated KYC workflow, security, storage or migration tests |
| New | `src/test/java/com/dosth/backend/kyc/KycPostmanFixture.java` | Opt-in local-only synthetic Postman token/file exporter; test sources only |
| New | `src/test/java/com/dosth/backend/kyc/KycWorkflowIntegrationTest.java` | Synthetic automated KYC workflow, security, storage or migration tests |
| New | `src/test/java/com/dosth/backend/kyc/LocalKycDocumentStorageTest.java` | Synthetic automated KYC workflow, security, storage or migration tests |

V1-V3 migrations, Dockerfile, pom.xml, original Admin Authentication implementation and existing Helper Management controllers/services remain unchanged. The only Customer Management source changes are the separately approved timestamp projection conversion.
