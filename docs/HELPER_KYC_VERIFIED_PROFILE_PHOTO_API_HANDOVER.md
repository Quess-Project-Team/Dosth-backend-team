# Helper KYC Verified Profile Photo API Handover

## Rollout setting

The backend accepts `PROFILE_PHOTO` on the existing KYC document endpoint. Set
`DOSTH_KYC_PROFILE_PHOTO_REQUIRED=true` to require it for applications created
after the setting is enabled. The default is `false` so older clients and
applications already in progress continue to submit the four existing KYC
documents. The API response does not expose this rollout setting; coordinate
the client release and server setting with the deployment owner.

Applications created before V29 have `profile_photo_required=false`. A rejected
application resubmitted while the setting is enabled must include a photo.

The existing backend KYC controller comments and HELPER_KYC_OPERATIONS.md mark
the frontend contract as provisional pending lead approval. This document
records the implemented API for review and does not represent that approval or
an external handoff.

## Mobile team

### Add the fifth KYC document

Add `PROFILE_PHOTO` to the mobile KYC document type and render a fifth field
labelled **Profile photograph**. Ask for a clear portrait of the Helper without
an identity document in the frame. Use the existing KYC upload and submission
flow. Do not add a second profile-photo upload or approval flow. The backend
currently exposes only `GET` for the Helper profile-picture route.

The current mobile KYC model contains the four existing document types. It
should also accept the backend document status `PENDING_APPROVAL` (the current
backend does not return `UPLOADED`). Continue to use the server's document
response as the source of truth for revision, status and rejection reason.

### Upload contract

```http
PUT /api/v1/helpers/me/kyc/documents/PROFILE_PHOTO?expected_version=12
Authorization: Bearer <helper_access_token>
Content-Type: multipart/form-data
```

The multipart field name is `file`. JPEG and PNG images are accepted. The
maximum source file size is 5 MiB. For this document the server also applies
the existing profile-image limits (maximum 4096 by 4096 pixels and 16 million
pixels), center-crops and resizes to 512 by 512, and re-encodes as PNG. The
returned `media_type` is therefore `image/png`. Invalid bytes, unsupported
formats and oversized uploads are rejected even when the multipart MIME type
claims otherwise.

```bash
curl -X PUT \
  'https://<api-host>/api/v1/helpers/me/kyc/documents/PROFILE_PHOTO?expected_version=12' \
  -H 'Authorization: Bearer <helper_access_token>' \
  -F 'file=@portrait.png;type=image/png'
```

The first revision returns HTTP 201; a replacement returns HTTP 200. Example
response (IDs and values are synthetic):

```json
{
  "document_id": 501,
  "document_type": "PROFILE_PHOTO",
  "revision": 1,
  "status": "PENDING_APPROVAL",
  "rejection_reason": null,
  "media_type": "image/png",
  "size_bytes": 24518,
  "uploaded_at": "2026-12-24T10:00:00Z",
  "reviewer_user_id": null,
  "reviewed_at": null,
  "application_version": 13
}
```

`expected_version` is required for uploads and must be refreshed after a
successful edit. Replacing a rejected document creates a new revision. The
older revision remains in private KYC storage according to existing retention
rules.

### Submission and status

Submit through the existing endpoint:

```http
POST /api/v1/helpers/me/kyc/submissions
Authorization: Bearer <helper_access_token>
Content-Type: application/json
```

```json
{"expected_version": 13}
```

`GET /api/v1/helpers/me/kyc` returns the current application and a
`documents` array. A required photo missing from an application returns HTTP
400 with code `VALIDATION_ERROR` and an error at
`errors["documents.PROFILE_PHOTO"]`. Version conflicts return HTTP 409
`KYC_CONFLICT`. General KYC errors use
`{timestamp,status,code,message,path,errors}`; upload size and content errors
use HTTP 413 `UPLOAD_TOO_LARGE` or HTTP 415 `UNSUPPORTED_MEDIA_TYPE`.

While the application is `SUBMITTED` or `IN_REVIEW`, uploaded KYC documents
cannot be edited through the draft upload flow. A `REJECTED` application must
replace every rejected document and then resubmit using the latest version.
The approved profile picture is assigned only when the existing Admin decision
is `APPROVED`.

### Helper and customer profile responses

`GET /api/v1/helpers/me/profile` includes `has_profile_picture` and
`profile_picture_version`. `GET /api/v1/helpers/me/profile-picture` returns
the authenticated Helper's image bytes. When there is no profile image, the
profile fields are `false` and `null`, and the binary endpoint returns not
found. The backend does not serve a default avatar; render the mobile app's
existing local placeholder.

The customer Previous Helpers endpoint is
`GET /api/v1/customers/me/recent-helpers`. Its response includes
`profilePictureUrl` and `profilePictureVersion`. The URL is
`/api/v1/public/helpers/{helperId}/profile-picture?v={version}` for an active,
approved Helper with an image; the fields are `null` when no publicly
deliverable picture exists. Use the existing bundled avatar placeholder when
the URL is null or the image request is unavailable. Service discovery uses
the existing profile URL fields in the same way.

KYC originals and revisions remain private. A Helper can read their own
document through `GET /api/v1/helpers/me/kyc/documents/{documentId}/content`.
Only an Admin can preview a KYC document through the Admin content endpoint
below. Never use a KYC document URL as a public profile URL.

## Admin Web team

### Detail and preview

The existing detail endpoint includes the fifth document in `documents`:

```http
GET /api/v1/admin/helpers/{helperId}/kyc
Authorization: Bearer <admin_access_token>
```

Each document has the existing response fields:
`document_id`, `document_type`, `revision`, `status`, `rejection_reason`,
`media_type`, `size_bytes`, `uploaded_at`, `reviewer_user_id`, `reviewed_at`,
and `application_version`. The new value is
`"document_type": "PROFILE_PHOTO"`; no new Admin API is required.

Use the existing authorized binary preview endpoint:

```http
GET /api/v1/admin/helpers/{helperId}/kyc/documents/{documentId}/content
Authorization: Bearer <admin_access_token>
```

It returns a private, no-store attachment. There is no public KYC document
content route. The UI should label this document **Profile photograph** and
present it alongside the other documents. Review every document ID returned
for the current submission, including the profile photograph when present.

### Review and decision

Start review using the current application version and submission number:

```http
POST /api/v1/admin/helpers/{helperId}/kyc/review
Content-Type: application/json
Authorization: Bearer <admin_access_token>
```

```json
{"expected_version": 13, "submission_number": 1}
```

Approve through the existing decision endpoint. Include one decision for every
document ID in the exact submitted snapshot:

```http
POST /api/v1/admin/helpers/{helperId}/kyc/decision
Content-Type: application/json
Authorization: Bearer <admin_access_token>
```

```json
{
  "expected_version": 14,
  "submission_number": 1,
  "decision": "APPROVED",
  "remarks": null,
  "document_decisions": [
    {"document_id": 497, "status": "APPROVED", "reason": null},
    {"document_id": 498, "status": "APPROVED", "reason": null},
    {"document_id": 499, "status": "APPROVED", "reason": null},
    {"document_id": 500, "status": "APPROVED", "reason": null},
    {"document_id": 501, "status": "APPROVED", "reason": null}
  ],
  "correction_fields": []
}
```

IDs above are examples only. Approval requires every submitted document to be
approved and no personal-information corrections. Rejection requires a
helper-visible `remarks` value and a reason for each rejected document. The
decision request accepts four documents for grandfathered/optional applications
and five when a profile photo was submitted; the server verifies the exact
document IDs against the submission snapshot.

On successful KYC approval, the backend automatically promotes the reviewed
`PROFILE_PHOTO` into the existing Helper profile-picture store. No separate
approval button or endpoint is needed. If profile storage is unavailable, the
decision does not commit, the previous profile photo is preserved, and the
Admin should refresh and retry after storage recovers. Surface a non-success
response without presenting the KYC application as approved.

## Deployment order and compatibility

1. Deploy the backend with V29 and keep
   `DOSTH_KYC_PROFILE_PHOTO_REQUIRED=false` while mobile clients still submit
   only four documents.
2. Release the Mobile field and response-model updates. Release Admin display
   and preview support for `PROFILE_PHOTO`.
3. Confirm client adoption and Admin review readiness, then enable
   `DOSTH_KYC_PROFILE_PHOTO_REQUIRED=true` for new applications. Existing
   applications keep their stored policy. Rejected applications resubmitted
   while the flag is enabled need a profile photograph.

The database change is additive and does not force approved Helpers to repeat
KYC. The photo is not part of booking eligibility. Do not roll the backend back
to a binary that cannot deserialize `PROFILE_PHOTO` after clients have begun
submitting it; keep the V29 schema and compatible backend until those records
are handled.
