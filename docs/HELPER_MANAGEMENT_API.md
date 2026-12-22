# Admin Helper Management API

## Overview

The Admin Helper Management API lists helpers, reads one helper, edits permitted profile fields, and deactivates an account. The responses contain actual PostgreSQL rows. Search, status filtering, summary counts, and refresh remain frontend operations. This module does not change helper approval, KYC, or ratings. `POST /api/v1/admin/helpers` is **BLOCKED BY ONBOARDING DESIGN** and has no endpoint: the current identity model cannot distinguish an admin-entered phone number from a verified helper identity.

## Authentication

All implemented endpoints are covered by the existing `/api/v1/admin/**` Spring Security rule. Send the **access JWT issued after Admin MFA verification**. Mutations also load the JWT subject as a current, ACTIVE ADMIN user before changing data and recording that actor:

```http
GET /api/v1/admin/helpers HTTP/1.1
Authorization: Bearer <admin-access-token>
Accept: application/json
```

The initial password response is an MFA challenge, not an access token. The refresh token is not accepted as an access token. See [LOCAL_SETUP.md](LOCAL_SETUP.md) for the existing Admin login and TOTP flow.

| Situation | HTTP status |
| --- | --- |
| Valid ADMIN access JWT | Endpoint-specific success status below |
| Missing, invalid, or expired JWT | `401` |
| Valid access JWT without ADMIN authority | `403` |
| Application or database failure | Non-success status, normally `500` |

Application exceptions use the existing `ApiError` structure (`timestamp`, `status`, `code`, `message`, `path`). Security-filter 401/403 bodies may differ. Clients should inspect the HTTP status and must not treat failures as an empty directory.

## Architecture and database source

`AdminHelperController` calls `HelperDirectoryService` for reads and `HelperManagementService` for mutations. Read methods use read-only transactions. `HelperProfileRepository` executes typed projection queries joining `helper_profiles.user_id = users.id`. The list query includes only `users.role = HELPER`, every helper approval status, and suspended/deactivated user accounts. It orders by `helper_profiles.created_at DESC, helper_profiles.user_id DESC`.

Mutations run in transactions. `HelperManagementRepository` locks the helper profile and user row, updates only permitted columns using parameterized SQL, and records the admin action in `audit_logs`. The actor is the existing numeric `users.id` in the signed access JWT subject. An error rolls back the mutation and audit together. Deactivation checks `bookings` before changing `users.status`.

The response selects only directory columns. It does not load KYC documents, credentials, recovery codes, tokens, or other sensitive records. No extra migration or table is required.

## Read all: `GET /api/v1/admin/helpers`

Successful requests return `200 OK` with an object containing one `data` array. An empty directory returns exactly `{"data":[]}`. This example is illustrative:

```json
{
  "data": [
    {
      "user_id": 1042,
      "full_name": "Example Helper",
      "phone": "+919000010042",
      "photo_object_key": null,
      "approval_status": "APPROVED",
      "rating_average": 4.80,
      "rating_count": 126,
      "acceptance_rate": 92.25,
      "approved_at": "2026-10-12T04:00:00Z",
      "created_at": "2026-09-28T08:15:00Z",
      "updated_at": "2026-10-12T04:00:00Z"
    }
  ]
}
```

| JSON field | Type | PostgreSQL source | Meaning |
| --- | --- | --- | --- |
| `user_id` | integer | `helper_profiles.user_id` | Helper primary key; also `users.id` |
| `full_name` | string | `helper_profiles.full_name` | Helper profile name |
| `phone` | string | `users.phone` | Stored phone value |
| `photo_object_key` | string or null | `helper_profiles.photo_object_key` | Object-storage key, not a public image URL |
| `approval_status` | string | `helper_profiles.approval_status` | `PENDING_APPROVAL`, `APPROVED`, `REJECTED`, or `SUSPENDED` |
| `rating_average` | decimal | `helper_profiles.rating_average` | Stored summary on the 0–5 scale |
| `rating_count` | integer | `helper_profiles.rating_count` | Stored summary count |
| `acceptance_rate` | decimal | `helper_profiles.acceptance_rate` | Stored percentage on the 0–100 scale |
| `approved_at` | UTC ISO-8601 string or null | `helper_profiles.approved_at` | May be null for any status |
| `created_at` | UTC ISO-8601 string | `helper_profiles.created_at` | Helper-profile creation; the UI's joined date |
| `updated_at` | UTC ISO-8601 string | `helper_profiles.updated_at` | Stored helper-profile update timestamp |

The API reads `helper_profiles.rating_average`, `rating_count`, and `acceptance_rate`. `acceptance_rate` is maintained transactionally from `helper_job_offers` on every offer transition to `ACCEPTED`, `REJECTED`, or `EXPIRED` using `ROUND(100.0 * ACCEPTED / NULLIF(ACCEPTED + REJECTED + EXPIRED, 0), 2)`, defaulting to `0.00` before a helper's first decided offer; `WITHDRAWN` and `PENDING` offers are excluded. `users.status` and `helper_profiles.approval_status` are different values; only the latter is returned. There is no request body. An empty directory is `{"data":[]}`.

## Read one: `GET /api/v1/admin/helpers/{id}`

Supply a positive numeric helper `user_id`. The endpoint returns `200 OK` with one object using exactly the fields shown above, without the list's `data` wrapper. It joins only a HELPER user and helper profile. A missing ID or a profile belonging to a different role returns `404`; a malformed, zero, negative, or out-of-range ID returns `400`. It has no request body. No KYC document or authentication data is returned.

```json
{"user_id":1042,"full_name":"Example Helper","phone":"+919000010042","photo_object_key":null,"approval_status":"APPROVED","rating_average":4.80,"rating_count":126,"acceptance_rate":92.25,"approved_at":"2026-10-12T04:00:00Z","created_at":"2026-09-28T08:15:00Z","updated_at":"2026-10-12T04:00:00Z"}
```

## Update: `PATCH /api/v1/admin/helpers/{id}`

Send `Content-Type: application/json` and at least one editable field. `full_name` must be a string with 1 to 150 non-whitespace characters after trimming. `photo_object_key` may be a nonblank string of at most 500 characters or explicit `null` to clear it. Omitted fields retain their stored values. Unknown fields are rejected, including `phone`, `user_id`, `approval_status`, KYC status, ratings, and acceptance metrics. A photo key is an object-storage reference, not a public URL; the API does not verify that the referenced object exists.

```http
PATCH /api/v1/admin/helpers/1042 HTTP/1.1
Authorization: Bearer <admin-access-token>
Content-Type: application/json

{"full_name":"Updated Helper","photo_object_key":null}
```

Success is `200 OK` with the same single-object representation as Read One, including the new `updated_at`. Invalid JSON, an empty object, invalid fields, or malformed ID returns `400`; an unknown helper returns `404`; a JWT whose subject is no longer an ACTIVE ADMIN user returns `403`. The API does not edit phone ownership, approval, or KYC. The `audit_logs` action is `HELPER_PROFILE_UPDATED`, with actor and target IDs and the database timestamp; sensitive before/after values are not logged.

## Deactivate: `DELETE /api/v1/admin/helpers/{id}`

This is a controlled soft deletion with no request body. When the helper has no booking in `SEARCHING`, `ASSIGNED`, `EN_ROUTE`, or `STARTED`, the API sets `users.status = DEACTIVATED` and returns `204 No Content`. A repeat request for an already deactivated helper also returns `204` and does not duplicate the audit record. If an active booking exists, it returns `409 Conflict` without changing the account. An unknown helper returns `404`; an invalid ID returns `400`. A successful state change creates an `audit_logs` row with `HELPER_DEACTIVATED`, actor, target, and timestamp.

The helper profile, approval status, KYC rows and status, bookings, ratings, and payment history remain intact. The admin directory and Read One still show deactivated helpers, but the current response contract does not expose `users.status`, so the UI cannot label a row as deactivated from this API. The frontend should refetch after deactivation and not assume the row disappears. If the UI needs a status badge, adding an account-status response field requires a coordinated contract update.

**Access limitation:** Existing issued JWT access tokens cannot be immediately revoked by this endpoint. Admin authentication checks account status for new login and refresh, but helper login, helper protected operations, and dispatch eligibility have no completed flow in this module. Their owners must check `users.status = ACTIVE` before accepting an operation or assignment. The current booking check uses the present database state; future booking assignment must check status and coordinate with deactivation to prevent a new active booking after the check. Do not present deactivation as immediate termination of an already issued access token.

## Create: `POST /api/v1/admin/helpers` — BLOCKED BY ONBOARDING DESIGN

There is no POST handler, request DTO, or helper-creation transaction. An authenticated request to this path currently receives `405 Method Not Allowed`. The schema has `users.phone`, `role`, and `status` but no verified-phone or pending administrative identity state. Creating a `users` row would risk treating an unverified phone number as an established helper identity. Define a separate helper onboarding and phone-verification model before adding this endpoint. Do not show an enabled Create form or promise `201`/duplicate-phone handling yet. The mobile helper registration and KYC flows remain separate.

## Local verification

From the repository root, with the existing environment configured as described in [LOCAL_DEVELOPMENT_SETUP.md](LOCAL_DEVELOPMENT_SETUP.md):

```powershell
.\scripts\check-dev.ps1
# After authorized API changes, refresh only the API:
.\scripts\start-dev.ps1 -ApiOnly
curl.exe -i http://localhost:8080/actuator/health
curl.exe -i http://localhost:8080/api/v1/admin/helpers
curl.exe -i http://localhost:8080/api/v1/admin/helpers/1
```

The health request should return `200` with status `UP`. Unauthenticated helper requests should return `401`. The full Maven suite uses PostgreSQL-backed tests with transactional fixture rollback and JWT authorization checks, including PATCH, active-booking conflicts, audit, and preservation of historical rows. Run it only with the dedicated test database and Redis DB 15 through `scripts/test-helper-mobile.ps1`; do not run it against the main development database or load/reset development seed data to test it. Run authenticated mutation smoke tests only against isolated data owned by the tester, using a legitimate Admin access token.

For a live authenticated check, first obtain a legitimate local Admin access JWT using the existing MFA process in `LOCAL_SETUP.md`. In PowerShell, enter it without echoing it to the terminal:

```powershell
$secureToken = Read-Host 'Admin access token' -AsSecureString
$accessToken = [System.Net.NetworkCredential]::new('', $secureToken).Password
try {
    Invoke-RestMethod -Method Get -Uri 'http://localhost:8080/api/v1/admin/helpers' -Headers @{ Authorization = "Bearer $accessToken" }
} finally {
    Remove-Variable accessToken, secureToken -ErrorAction SilentlyContinue
}
```

This live check requires an existing enrolled Admin; automated tests do not create one. Do not print, log, or commit the token.

## Frontend integration

Replace the sample array with `response.data`. Keep existing client-side search by `full_name`, `phone`, and `user_id`; filter by `approval_status`; derive counts from the complete array; refetch the endpoint on Refresh. Read One can populate the edit form. Submit only changed allowed fields to PATCH, then replace the row with the returned object or refetch the list. Show a confirmation dialog before DELETE that explains the account will be deactivated while history remains. On `204`, refetch and retain the row in the directory; on `409`, explain that active work must finish first. Disable Create until onboarding design is agreed and the API exists. Display null `approved_at` and `photo_object_key` safely. A photo object key needs a separate authorized image-resolution mechanism before it can be used as a browser URL.

The existing frontend must attach the post-MFA access JWT and handle `401`, `403`, and server errors separately from an empty `data` array. For a browser on another origin, use the team's same-origin development proxy or coordinate CORS support with the security owner; this module does not change shared security configuration.

## Scope limits and next decisions

The list has no pagination, server-side search, server-side filtering, or summary endpoint. Frontend counts and searches describe the full loaded list. Revisit pagination and the accompanying count/search contract if the directory grows beyond a practical response size. Phone editing requires a separate verified identity-management decision. Helper approval and KYC document upload, review, OCR, authenticity, and storage are separate unfinished workflows and are not implied by this CRUD module. The remaining design tasks are helper onboarding and phone verification, dispatch and helper-operation status enforcement, and a frontend decision about exposing account status.
