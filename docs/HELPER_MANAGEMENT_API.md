# Admin Helper Management API

## Overview

`GET /api/v1/admin/helpers` returns the complete helper directory for the current read-only Admin UI. The response contains actual PostgreSQL rows. Search, status filtering, summary counts, and refresh remain frontend operations. This module does not change helper approval, KYC, ratings, or accounts.

## Authentication

The endpoint is covered by the existing `/api/v1/admin/**` Spring Security rule. Send the **access JWT issued after Admin MFA verification**:

```http
GET /api/v1/admin/helpers HTTP/1.1
Authorization: Bearer <admin-access-token>
Accept: application/json
```

The initial password response is an MFA challenge, not an access token. The refresh token is not accepted as an access token. See [LOCAL_SETUP.md](LOCAL_SETUP.md) for the existing Admin login and TOTP flow.

| Situation | HTTP status |
| --- | --- |
| Valid ADMIN access JWT | `200` |
| Missing, invalid, or expired JWT | `401` |
| Valid access JWT without ADMIN authority | `403` |
| Application or database failure | Non-success status, normally `500` |

Application exceptions use the existing `ApiError` structure (`timestamp`, `status`, `code`, `message`, `path`). Security-filter 401/403 bodies may differ. Clients should inspect the HTTP status and must not treat failures as an empty directory.

## Architecture and database source

`AdminHelperController` calls `HelperDirectoryService` in a read-only transaction. `HelperProfileRepository` executes one typed projection query joining `helper_profiles.user_id = users.id`. The query includes only `users.role = HELPER`, every helper approval status, and suspended/deactivated user accounts. It orders by `helper_profiles.created_at DESC, helper_profiles.user_id DESC`.

The response selects only directory columns. It does not load KYC documents, credentials, recovery codes, tokens, or other sensitive records. No extra migration or table is required.

## Response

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

The API reads the stored rating and acceptance summaries. It does not calculate or repair them. The database has no implemented summary-maintenance process, and acceptance-offer event definitions are not established. Zero can mean a stored default; the UI should not present it as a verified performance calculation. `users.status` and `helper_profiles.approval_status` are different values; only the latter is returned.

## Local verification

From the repository root, with the existing environment configured as described in [LOCAL_SETUP.md](LOCAL_SETUP.md):

```powershell
docker compose ps
.\mvnw.cmd -B clean verify
docker compose up -d --build api
curl.exe -i http://localhost:8080/actuator/health
curl.exe -i http://localhost:8080/api/v1/admin/helpers
```

The health request should return `200` with status `UP`. The unauthenticated helper request should return `401`. The Maven suite includes PostgreSQL-backed tests with transactional fixture rollback and JWT authorization checks. Do not load or reset development seed data to run these tests.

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

Replace the sample array with `response.data`. Keep existing client-side search by `full_name`, `phone`, and `user_id`; filter by `approval_status`; derive counts from the complete array; refetch the endpoint on Refresh. Display null `approved_at` and `photo_object_key` safely. A photo object key needs a separate authorized image-resolution mechanism before it can be used as a browser URL.

The existing frontend must attach the post-MFA access JWT and handle `401`, `403`, and server errors separately from an empty `data` array. For a browser on another origin, use the team's same-origin development proxy or coordinate CORS support with the security owner; this module does not change shared security configuration.

## Scope limits

This endpoint has no pagination, server-side search, server-side filtering, summary endpoint, or mutation action. Because it returns the full list, frontend counts and searches describe that full loaded list. Revisit pagination and the accompanying count/search contract if the directory grows beyond a practical response size. The API does not immediately revoke an already-issued JWT when an Admin logs out; this is existing authentication behavior.
