# DOSTH Helper KYC API — PROVISIONAL

**Local implementation, 16 November 2026. Pooja K Yadav's approval is required before frontend handoff.**
The mobile/MVP PDFs were unavailable; this contract implements the reproduced requirements.
No frontend repository was modified. No claim of production readiness or official UIDAI verification is made.

## Authentication and common rules

Base URL: `http://127.0.0.1:8080`. Use HTTPS in a reviewed deployment.

Every helper request requires `Authorization: Bearer <helper-access-JWT>`.
Every Admin request requires an ACTIVE ADMIN's access JWT. A role claim alone is insufficient:
the current account is reloaded from PostgreSQL. Helper KYC operations also reject independently
suspended helpers. An Admin token cannot act as a helper, including a token with both authorities.

The existing signature, expiry, issuer, audience and `token_type=access` validation is unchanged.
Current issuer: `dosth-backend`; current required audience: `dosth-admin`.
The authentication owner must agree the helper token contract without relaxing these checks.
There is no production helper OTP or token-mint endpoint in this change.
KYC never creates user accounts or helper profiles; onboarding must establish them first.

The phone comes from `users.phone`, cannot be patched, and is returned read-only.
`phone_verification_established=false` means this checkout has no verified-phone evidence model.
It is not a claim that OTP verification occurred.

All mutations require the latest `expected_version`. GET the application after a conflict.
Versions increment on personal, category, document, submission and review changes.
Missing/invalid versions return 400; stale versions/state transitions return 409.
`submission_number` additionally pins Admin actions to the reviewed submission.

JSON request properties use snake_case and unknown/protected properties are rejected.
The queue retains the existing page-envelope convention `content,page,size,totalElements`.
Responses use DTOs; no document storage keys, absolute paths, original filenames or raw bytes appear in JSON.
Personal JSON responses and binary downloads use `Cache-Control: no-store`.

## Endpoint index

| Role | Method | URL | Request | Success |
|---|---|---|---|---|
| HELPER | GET | /api/v1/helpers/me/kyc | None | 200 application/draft |
| HELPER | PATCH | /api/v1/helpers/me/kyc | Personal patch | 200 application |
| HELPER | GET | /api/v1/helpers/me/kyc/categories | None | 200 available/selected categories and version |
| HELPER | PUT | /api/v1/helpers/me/kyc/categories | Category selection | 200 categories/version |
| HELPER | PUT | /api/v1/helpers/me/kyc/documents/{documentType} | Multipart file + expected_version | 201 first revision; 200 replacement |
| HELPER | GET | /api/v1/helpers/me/kyc/documents/{documentId} | None | 200 metadata |
| HELPER | GET | /api/v1/helpers/me/kyc/documents/{documentId}/content | None | 200 image attachment |
| HELPER | DELETE | /api/v1/helpers/me/kyc/documents/{documentId}?expected_version={version} | No body | 204 |
| HELPER | POST | /api/v1/helpers/me/kyc/submissions | Version | 200 application |
| ADMIN | GET | /api/v1/admin/kyc/applications | Optional status/page/size | 200 queue |
| ADMIN | GET | /api/v1/admin/helpers/{helperId}/kyc | None | 200 application |
| ADMIN | GET | /api/v1/admin/helpers/{helperId}/kyc/documents/{documentId}/content | None | 200 submitted image |
| ADMIN | POST | /api/v1/admin/helpers/{helperId}/kyc/review | Version + submission number | 200 application |
| ADMIN | POST | /api/v1/admin/helpers/{helperId}/kyc/decision | Full decision | 200 application |
| ADMIN | GET | /api/v1/admin/helpers/{helperId}/kyc/history | None | 200 events + immutable submissions |

The same application GET supplies status/review results; the same submission POST performs resubmission.
The same document PUT creates the next revision. No duplicate status/resubmit/replacement APIs are necessary.

## Personal information

PATCH example:

```json
{
  "expected_version": 0,
  "full_legal_name": "Synthetic Test Helper",
  "date_of_birth": "1995-01-01",
  "address_line1": "Synthetic Street",
  "address_line2": null,
  "city": "Test City",
  "state": "Test State",
  "pin_code": "560001"
}
```

Draft fields may be omitted or null. Omission preserves the stored value; null clears it.
An empty patch is rejected. Supplied text must be nonblank and contain no control characters.
Legal name is limited to 150 characters, address lines to 250 each, city/state to 100.
DOB must be a past ISO date; no unapproved minimum-age policy is invented.
PIN (`pin_code`) is validated as-supplied (no trimming) against Indian civilian PIN format rules:
- 6 ASCII digits, first digit `1`–`8` (`0` is invalid; `9` is reserved for the Army Postal Service / Field Post Offices)
- No six identical digits (e.g. `111111`, `222222`, ..., `888888`)
- No ascending or descending consecutive six-digit runs (e.g. `123456`, `234567`, `654321`, `543210`)
- Baseline format violations return `"A six-digit Indian PIN is required"`; `9`-prefixed, repeated-digit, or straight-run values return `"Enter a valid Indian PIN code"` under `errors.pin_code`.
- Note: this validates the PIN format only, not whether the PIN is assigned to an active post office.
All fields except address_line2 are required at submission.
The legal name is separate from the existing Admin-editable helper display name.

First GET does not create database records: an established helper without an application gets
an empty DRAFT representation, version 0. The first mutation creates the application transactionally.

Representative application response (timestamps/IDs are illustrative):

```json
{
  "helper_id": 101,
  "registered_mobile": "synthetic-phone",
  "phone_verification_established": false,
  "personal_information": {
    "full_legal_name": "Synthetic Test Helper",
    "date_of_birth": "1995-01-01",
    "address_line1": "Synthetic Street",
    "address_line2": null,
    "city": "Test City",
    "state": "Test State",
    "pin_code": "560001"
  },
  "status": "DRAFT",
  "version": 1,
  "submission_number": 0,
  "reviewer_user_id": null,
  "reviewer_remarks": null,
  "submitted_at": null,
  "reviewed_at": null,
  "selected_categories": [],
  "documents": [],
  "review_history": []
}
```

## Categories

GET returns `available` active categories, `selected` categories with their current active flag, and `version`.
PUT accepts:

```json
{"expected_version":1,"category_ids":[201,202]}
```

IDs are illustrative: always use IDs from the API. Selection replaces the saved set.
Empty selection is permitted in a draft, but submission requires at least one active category.
Duplicate, nonexistent and inactive IDs are rejected; at most 100 IDs are accepted.
The existing catalogue is preserved. V5 treats Home Cleaning as Cleaning's equivalent and only
adds missing mobile categories. Other existing active categories remain available.

## Four document slots

Exact case-sensitive values:

- GOVERNMENT_ID_FRONT
- GOVERNMENT_ID_BACK
- ADDRESS_PROOF
- SELFIE_WITH_ID

Each slot has independent metadata, revision and review state.

Multipart fields: `file` and nonnegative integer `expected_version`.
Do not set a multipart boundary manually in Postman.

```powershell
curl.exe -X PUT "http://127.0.0.1:8080/api/v1/helpers/me/kyc/documents/GOVERNMENT_ID_FRONT" `
  -H "Authorization: Bearer $env:DOSTH_HELPER_ACCESS_TOKEN" `
  -F "expected_version=2" `
  -F "file=@target/postman/synthetic-id.png"
```

The default limit is 5 MiB; request limit is 6 MiB including multipart overhead.
JPEG/PNG signatures, image decode, dimensions (20 million pixels by default) and configured
allowlist are checked. Accepted images are re-encoded to remove incidental metadata/trailing
content; the stored normalized bytes are the evidence referenced by the submission.
Normalized size is checked again. File extension/client MIME are not trusted.
PDF and HEIC are rejected with 415; adding them requires an approved safe parser/contract.

Metadata example:

```json
{
  "document_id": 301,
  "document_type": "GOVERNMENT_ID_FRONT",
  "revision": 1,
  "status": "PENDING_APPROVAL",
  "rejection_reason": null,
  "media_type": "image/png",
  "size_bytes": 120,
  "uploaded_at": "2026-11-16T10:00:00Z",
  "reviewer_user_id": null,
  "reviewed_at": null,
  "application_version": 3
}
```

The application response includes current documents; GET metadata also supports an owned,
retained revision. Deleted/purged or another helper's documents return 404.
Binary responses include attachment disposition with a generated safe filename,
`X-Content-Type-Options: nosniff`, Content-Type, Content-Length and no-store.
Admin downloads are limited to revisions referenced by a submitted snapshot, including
retained older reviewed revisions. Draft-only uploads are not available through Admin download.

Editing is allowed only in DRAFT/REJECTED. A replacement creates a new row/file and retires the
previous revision. An accepted document may be retained across resubmission.
Deletion is limited to current, non-approved documents in editable states. It creates a tombstone
and queues physical cleanup; reviewed evidence follows retention. Approved application edits,
approved-document deletion and edits during submission/review return 409.

## Submission and review lifecycle

`DRAFT -> SUBMITTED -> IN_REVIEW -> APPROVED | REJECTED`

Corrections remain REJECTED until explicit resubmission. Resubmission increments
`submission_number` and returns to SUBMITTED; no redundant RESUBMITTED state exists.
An append-only RESUBMITTED event identifies that action.

POST submissions:

```json
{"expected_version":6}
```

Submission validates complete personal fields, an ACTIVE HELPER, category selection, all four
current usable files and permitted state/version. Rejected documents must be replaced.
Fields explicitly rejected by the reviewer must differ from the previous submitted snapshot.
The backend freezes personal information, categories and document mutation while SUBMITTED/IN_REVIEW.

Every submission persists immutable snapshot rows containing personal information, category
IDs/names and exact document IDs/types/revisions. Review history does not depend on mutable file URLs.
No automatic timer approves KYC.

## Admin queue, review and decisions

Queue: `?status=SUBMITTED&page=0&size=20`.
Status may be SUBMITTED, IN_REVIEW, APPROVED or REJECTED; omit for all non-draft applications.
DRAFT is excluded (passing `status=DRAFT` returns `400`).
Default sort places pending applications (`SUBMITTED`, `IN_REVIEW`) first, followed by terminal
decisions (`APPROVED`, `REJECTED`), ordered newest `submitted_at` first (`submitted_at DESC,
helper_id DESC`).
Page starts at zero; size is 1–100. Response returns `{ content, page, size, totalElements }`;
clients must paginate across `page` and `size` using `totalElements`.
Items expose helper_id, full_legal_name, status, version, submission_number, submitted_at,
reviewer_user_id; full address/phone/documents are retrieved only through detail.

Start review:

```json
{"expected_version":7,"submission_number":1}
```

Only SUBMITTED may enter IN_REVIEW. The acting Admin becomes the reviewer.
A different Admin cannot decide the claimed review; reassignment is not in this release.

Decision:

```json
{
  "expected_version":8,
  "submission_number":1,
  "decision":"REJECTED",
  "remarks":"Synthetic ID front is unclear; upload a clearer image.",
  "document_decisions":[
    {"document_id":301,"status":"REJECTED","reason":"Synthetic image unclear"},
    {"document_id":302,"status":"APPROVED","reason":null},
    {"document_id":303,"status":"APPROVED","reason":null},
    {"document_id":304,"status":"APPROVED","reason":null}
  ],
  "correction_fields":[]
}
```

Review exactly four unique submitted IDs. Each document status is APPROVED or REJECTED.
Rejection requires helper-visible remarks (maximum 2000 characters), plus a rejected document
with its own reason or one/more personal `correction_fields`.
Allowed correction field names are the seven personal keys.
For personal-only rejection, all documents may be APPROVED and correction_fields identifies the issue.
Approval requires all documents APPROVED and no correction fields.
Use `decision:"APPROVED"` for approval; remarks are optional.
All reviewer remarks/reasons in this contract are helper-visible; there is no internal-notes field.

The application decision, document decisions, helper approval projection, event and sanitized
audit entry commit together. Row locks and versions permit only one competing decision.
Approval never updates users.status and never clears helper_profiles.approval_status=SUSPENDED.

History returns `events` and `submissions`.
Events contain event_id, submission_number, event_type, actor_user_id, from_status, to_status,
remarks, document_decisions, correction_fields and created_at.
Submissions contain submission_number, personal_information, categories, documents and submitted_at.
Use snapshots when displaying historical submitted information; a rejected application's current
draft may already contain corrections that have not yet been resubmitted.

## Error contract

KYC adds field errors to the existing timestamp/status/code/message/path shape:

```json
{
  "timestamp":"2026-11-16T10:00:00Z",
  "status":400,
  "code":"VALIDATION_ERROR",
  "message":"KYC validation failed",
  "path":"/api/v1/helpers/me/kyc",
  "errors":{"pin_code":"A six-digit Indian PIN is required"}
}
```

Submission document errors use keys such as `documents.GOVERNMENT_ID_FRONT`.
No rejected sensitive values appear in errors.

| Status | Meaning |
|---|---|
| 400 | Invalid JSON, protected/unknown property, missing field/part, invalid enum/category or incomplete submission |
| 401 | Missing/invalid/expired access JWT |
| 403 | Wrong role, inactive actor, suspended helper or unavailable authenticated identity |
| 404 | Missing profile/application/document or cross-helper document access |
| 409 | Stale version/submission, frozen state, duplicate submission, wrong review owner or conflicting decision |
| 413 | File/request exceeds configured upload limit |
| 415 | Unsupported file/content type |
| 500 | Database/unexpected failure; never an empty successful result |
| 503 | Filesystem/integrity access failure; never a successful upload |

Security-filter 401/403 bodies follow existing Spring Security behavior and may not use this JSON.
An absent helper profile is 404; onboarding must supply it before KYC.

## Mobile and Admin integration

Mobile: obtain a real helper JWT from the authentication owner, GET draft/categories, save Step 1,
save selections/upload each slot in Step 2 while retaining returned versions, then POST submission.
Step 3 polls GET. On rejection, show reviewer_remarks and document rejection_reason, replace only
necessary documents/correct fields, then resubmit. Refresh on 409 instead of blind retries.

Admin: retain the existing Helper Management APIs. Open the separate KYC detail/history route from
a helper row, fetch document bytes with bearer authentication (use an authenticated fetch/blob in
a web UI; never construct static URLs), start review and post a complete decision.
Do not infer account activation from approval_status. Directory response fields are unchanged.

The eligibility service checks account/role, independent helper approval, application approval
and four approved usable documents. Availability/dispatch/assignment services do not exist here:
their owners must call it within the assignment transaction. Production dispatch enforcement is pending.

## Postman

Import:
- `docs/postman/DOSTH-Helper-KYC.postman_collection.json`
- `docs/postman/DOSTH-KYC.local.postman_environment.json`

The committed environment has no tokens/passwords. Set real tokens through legitimate authentication,
or generate synthetic LOCAL fixtures as described in HELPER_KYC_OPERATIONS.md.
Select synthetic files in all four upload requests (or use the generated local collection).
Set category_id from the category response.
Folders 1–4 exercise submission -> rejection -> replacement -> resubmission -> approval.
Folder 0 uses existing Admin MFA and is optional when using synthetic fixture tokens.
Folder 5 checks expected security/state failures after approval.
Scripts save versions, IDs and reviewed document lists only on successful responses.
Do not run the optional real Admin login folder with blank credentials.
Do not share generated private environments.

Approval outstanding: Pooja's contract approval, actual mobile OTP integration, document-format/age
policy, Aadhaar consent/masking/alternative IDs and real-data retention/security approval.
