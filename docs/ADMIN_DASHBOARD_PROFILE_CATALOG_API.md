# Admin Dashboard, Profile, and Catalog (Categories & Rates) API

Base path: `/api/v1/admin`

This document details the backend specification and implementation for the Admin Dashboard (D1), Admin Profile (P1), and Category Catalog & Rate Management (C1–C5) APIs on the `feat/admin-dashboard-profile-catalog` branch.

---

## Authentication & Authorization

All endpoints in this specification require an active admin bearer access token:

```http
Authorization: Bearer <admin-access-token>
```

- Unauthenticated requests receive HTTP `401 Unauthorized`.
- Authenticated requests bearing `CUSTOMER` or `HELPER` roles receive HTTP `403 Forbidden`.
- Suspended, deactivated, or soft-deleted admin accounts receive HTTP `401 Unauthorized` (`ACCOUNT_INACTIVE`).
- Revoked admin sessions (stale `tv` claim after password change or invalidation) receive HTTP `401 Unauthorized` (`TOKEN_REVOKED`).
- Admins with `mustChangePassword = true` receive HTTP `403 Forbidden` (`PASSWORD_CHANGE_REQUIRED`) on all routes except `GET /api/v1/admin/auth/me`, `POST /api/v1/admin/auth/change-password`, and `POST /api/v1/admin/auth/logout`.
- Admin access tokens are verified against the configured issuer (`dosth-backend`) and audience (`dosth-admin`).

---

## Summary of Implemented Endpoints

| ID | Method | Path | Purpose | Audit Action |
|---|---|---|---|---|
| **D1** | `GET` | `/api/v1/admin/dashboard` | Aggregated marketplace operations and financial dashboard | — (Read-only) |
| **P1** | `GET` | `/api/v1/admin/auth/me` | Authenticated admin user identity and session summary | — (Read-only) |
| **P2** | `POST` | `/api/v1/admin/auth/change-password` | Change admin password (requires username, current password, and live TOTP code; rotates `token_version`) | `ADMIN_PASSWORD_CHANGED` |
| **A1–A6** | `GET`/`POST`/`PATCH`/`DELETE` | `/api/v1/admin/admins/**` | Admin account lifecycle management — see [ADMIN_MANAGEMENT_API.md](ADMIN_MANAGEMENT_API.md) | `ADMIN_CREATED` / `ADMIN_DEACTIVATED` / `ADMIN_REACTIVATED` / `ADMIN_DELETED` / `ADMIN_TEMP_PASSWORD_RESET` |
| **C1** | `GET` | `/api/v1/admin/categories` | Paginated catalog categories with current rates and counts | — (Read-only) |
| **C2** | `POST` | `/api/v1/admin/categories` | Create a new active category (rate-less) | `CATEGORY_CREATED` |
| **C3** | `PATCH` | `/api/v1/admin/categories/{id}` | Update category details or soft-deactivate | `CATEGORY_UPDATED` / `CATEGORY_DEACTIVATED` |
| **C4** | `GET` | `/api/v1/admin/categories/{id}/rates` | Chronological rate and commission history | — (Read-only) |
| **C5** | `POST` | `/api/v1/admin/categories/{id}/rates` | Publish and schedule new hourly rates and commissions | `CATEGORY_RATE_PUBLISHED` |
| **C6** | `DELETE` | `/api/v1/admin/categories/{id}` | Hard-delete an unreferenced category | `CATEGORY_DELETED` |

---

## D1: Admin Dashboard (`GET /api/v1/admin/dashboard`)

Returns real-time marketplace metrics across customer registrations, helper approval pipelines, KYC applications, booking statuses, payment gross collection, financial platform earnings, and catalog health.

### Query Parameters

| Parameter | Type | Default | Description |
|---|---|---|---|
| `from` | ISO date (`YYYY-MM-DD`) | Today − 30 days | Start date in `Asia/Kolkata` time zone (inclusive, midnight `00:00:00+05:30`) |
| `to` | ISO date (`YYYY-MM-DD`) | Today | End date in `Asia/Kolkata` time zone (inclusive, end of day `23:59:59.999+05:30`) |

### Validation Rules
- `from` must be on or before `to`; otherwise returns HTTP `400` with code `INVALID_DATE_RANGE`.
- Date range between `from` and `to` must not exceed 366 days; otherwise returns HTTP `400` with code `INVALID_DATE_RANGE`.
- All monetary metrics are formatted to scale 2 with `RoundingMode.HALF_UP` (e.g. `0.00`).
- All sub-aggregations are guaranteed non-null (zero-safe).

### Response Schema (`200 OK`)

```json
{
  "customers": {
    "total": 1250,
    "active": 1180,
    "blocked": 70,
    "newInRange": 45
  },
  "helpers": {
    "total": 310,
    "byApprovalStatus": {
      "PENDING_APPROVAL": 15,
      "APPROVED": 280,
      "REJECTED": 10,
      "SUSPENDED": 5
    },
    "activeAccounts": 275,
    "newInRange": 12,
    "activeApprovedHelpers": 260,
    "activePendingHelpers": 10,
    "suspendedHelpers": 20,
    "deactivatedHelpers": 15
  },
  "kyc": {
    "pendingReview": 15,
    "inReview": 4,
    "approved": 280,
    "rejected": 10,
    "draft": 22,
    "newestPendingAgeHours": 6
  },
  "bookings": {
    "total": 4500,
    "byStatus": {
      "SEARCHING": 2,
      "ASSIGNED": 8,
      "EN_ROUTE": 5,
      "STARTED": 12,
      "COMPLETED": 4100,
      "PAID": 3950,
      "CANCELLED": 320,
      "NO_HELPER": 25,
      "DISPUTED": 3
    },
    "createdInRange": 180,
    "completedInRange": 165
  },
  "payments": {
    "countByStatus": {
      "CREATED": 5,
      "PENDING": 3,
      "SUCCESS": 3950,
      "FAILED": 42,
      "REFUNDED": 10
    },
    "paidInRangeCount": 160,
    "grossCollectedInRange": 84250.00,
    "failedInRange": 2
  },
  "earnings": {
    "platformCommissionInRange": 12637.50,
    "gatewayFeesInRange": 1980.20,
    "helperEarningsInRange": 69632.30
  },
  "catalog": {
    "activeCategories": 12,
    "inactiveCategories": 2,
    "categoriesWithoutCurrentRate": 1
  },
  "generatedAt": "2026-11-19T09:30:00Z",
  "range": {
    "from": "2026-10-20",
    "to": "2026-11-19"
  }
}
```

---

Helper metric definitions (Bug_025):

- `total`: all registered accounts with the HELPER role, including accounts without a profile.
- `activeAccounts`: all ACTIVE Helper accounts. Its existing meaning is unchanged.
- `activeApprovedHelpers`: ACTIVE accounts with an APPROVED Helper profile.
- `activePendingHelpers`: ACTIVE accounts with a PENDING_APPROVAL Helper profile.
- `suspendedHelpers` / `deactivatedHelpers`: Helper accounts with the corresponding account status, regardless of profile approval.
- `byApprovalStatus`: profile approval counts across all Helper account statuses; its existing meaning and keys are unchanged.
- `newInRange`: Helper accounts created within the requested date range. Other Helper counts remain global current snapshots.

The four additional fields are additive. Profile approval does not establish approved KYC applications, usable KYC documents, online presence, or dispatch eligibility. `activePendingHelpers` is distinct from the submitted/in-review KYC queue.

Global counts use a single conditional aggregate over users and their one-to-one profiles. They are independent of directory pagination, search and filters. Consumers using older responses must treat missing new fields as unavailable, not zero or an inferred profile-approval count.

Approved UI mapping preserves existing cards: Dashboard Registered Helpers uses `total`, Active Helpers uses `activeAccounts`, Verified Helpers uses the existing APPROVED profile bucket, and Pending KYC uses the existing submitted/in-review KYC metrics. Helper Management Total, Approved and Deactivated cards use `total`, `activeApprovedHelpers` and `deactivatedHelpers` respectively. No label or layout changes are required.

## P1: Admin Profile (`GET /api/v1/admin/auth/me`)

Returns the profile and session attributes for the authenticated admin actor.

### Security Guarantees
- Strictly requires an admin bearer token; does not allow public or non-admin access.
- Never serializes sensitive credentials, password hashes, encryption keys, or MFA secrets.

### Response Schema (`200 OK`)

```json
{
  "userId": 10001,
  "username": "opsadmin",
  "role": "ADMIN",
  "accountStatus": "ACTIVE",
  "totpEnabled": true,
  "createdAt": "2026-01-01T00:00:00Z",
  "updatedAt": "2026-01-15T12:00:00Z",
  "tokenExpiresAt": "2026-01-15T12:15:00Z",
  "mustChangePassword": false
}
```

---

## P2: Change Admin Password (`POST /api/v1/admin/auth/change-password`)

Allows an authenticated admin (including when `mustChangePassword = true`) to change their password after re-authenticating with their username, current password, and live 6-digit TOTP authenticator code.

### Request Body

```json
{
  "username": "opsadmin",
  "currentPassword": "<current-password>",
  "newPassword": "<new-strong-password>",
  "totpCode": "123456"
}
```

### Behaviour & Error Responses
- Re-authentication checks normalized `username`, `currentPassword` (BCrypt), and live `totpCode` via `TotpService` + `last_totp_step` replay protection (TOTP is not consumed if username/password fails; admins with `totp_enabled = false` are also rejected).
- Any failed re-authentication returns HTTP `400 Bad Request` (`INVALID_CREDENTIALS`: `"Invalid username, password or authentication code"`) — never `401` or `403`.
- Failures are counted per admin user ID and IP (`RedisLoginAttemptLimiter`); exceeding the limit returns HTTP `429 Too Many Requests` (`TOO_MANY_REQUESTS`) with `Retry-After` (or `503` if Redis is unavailable).
- Missing/malformed fields or weak `newPassword` return HTTP `400 Bad Request` (`VALIDATION_ERROR` with `fieldErrors`).
- On success (`200 OK`): clears `mustChangePassword`, records `passwordChangedAt`, increments `token_version`, revokes all active refresh tokens, writes `ADMIN_PASSWORD_CHANGED` audit log (without passwords or TOTP codes), and returns a fresh `AdminTokenResponse` (`accessToken`, `refreshToken`, `tokenType`, `expiresIn`, `mustChangePassword: false`).

---

## C1: List Categories (`GET /api/v1/admin/categories`)

Retrieves paginated categories with their current rates and aggregated helper/booking counts in single grouped queries (zero N+1 queries).

### Query Parameters

| Parameter | Type | Default | Description |
|---|---|---|---|
| `page` | integer | `0` | Zero-based page number (must be >= 0) |
| `size` | integer | `20` | Page size between 1 and 100 |
| `active` | boolean | — | Filter by active state (`true` or `false`); null for all |
| `q` | string | — | Optional search query; case-insensitive match on name or description (special SQL wildcard characters `%`, `_`, `\` are escaped) |

### Response Schema (`200 OK`)

```json
{
  "content": [
    {
      "id": 1,
      "name": "Cleaning",
      "description": "Standard home cleaning and housekeeping",
      "active": true,
      "hasRate": true,
      "createdAt": "2026-01-01T00:00:00Z",
      "updatedAt": "2026-01-10T10:00:00Z",
      "currentRate": {
        "id": 101,
        "hourlyRate": 300.00,
        "minimumHours": 1.0,
        "commissionPercent": 15.00,
        "effectiveFrom": "2026-01-01T00:00:00Z",
        "effectiveTo": null
      },
      "helperCount": 24,
      "bookingCount": 150
    }
  ],
  "page": 0,
  "size": 20,
  "totalElements": 1,
  "totalPages": 1,
  "first": true,
  "last": true
}
```

---

## C2: Create Category (`POST /api/v1/admin/categories`)

Creates a new active category. Categories are initially created without rates (`hasRate = false`, `currentRate = null`).

### Request Body

```json
{
  "name": "Appliance Repair",
  "description": "Kitchen and laundry appliance maintenance"
}
```

### Constraints & Auditing
- `name` is mandatory, trimmed, 1–100 characters.
- Duplicate names (case-insensitive) are rejected with HTTP `409 Conflict` (`CATEGORY_NAME_TAKEN`). Enforced both in service and by unique partial index `uq_categories_name_lower`.
- Automatically writes an audit log: `action = 'CATEGORY_CREATED'`, `entity_type = 'categories'`, `entity_id = <category.id>`.

---

## C3: Update Category (`PATCH /api/v1/admin/categories/{id}`)

Partially updates category metadata or modifies active status (soft-deactivation).

### Request Body

```json
{
  "name": "Major Appliance Repair",
  "description": "Certified appliance inspection and repairs",
  "active": false
}
```

### Soft-Deactivation & Impact Analysis
- Categories referenced by historical bookings, helper skill mappings, or tasks must be soft-deactivated (`active = false`) rather than hard-deleted. Unreferenced categories (including those with only `category_rates` rate history) may be hard-deleted via `DELETE /api/v1/admin/categories/{id}`.
- When `active` is changed to `false`, the response includes an `impact` object calculating:
  - `helperCount`: Number of approved helpers currently mapped to this category.
  - `activeBookingCount`: Number of bookings currently in progress (`SEARCHING`, `ASSIGNED`, `EN_ROUTE`, `STARTED`).
- Auditing:
  - Writes `action = 'CATEGORY_UPDATED'` when attributes change.
  - Writes `action = 'CATEGORY_DEACTIVATED'` when `active` transitions from `true` to `false`.

---

## C4: Rate History (`GET /api/v1/admin/categories/{id}/rates`)

Returns the complete chronological rate and commission version history for a category.

### Computed Status Definitions
- **`CURRENT`**: `effective_from <= NOW() AND (effective_to IS NULL OR effective_to > NOW())`
- **`SCHEDULED`**: `effective_from > NOW() AND (effective_to IS NULL OR effective_to > NOW())`
- **`EXPIRED`**: `effective_to IS NOT NULL AND effective_to <= NOW()`

### Response Schema (`200 OK`)

```json
[
  {
    "id": 102,
    "categoryId": 1,
    "hourlyRate": 350.00,
    "minimumHours": 1.5,
    "commissionPercent": 12.50,
    "effectiveFrom": "2026-12-01T00:00:00Z",
    "effectiveTo": null,
    "createdAt": "2026-11-19T08:00:00Z",
    "status": "SCHEDULED"
  },
  {
    "id": 101,
    "categoryId": 1,
    "hourlyRate": 300.00,
    "minimumHours": 1.0,
    "commissionPercent": 15.00,
    "effectiveFrom": "2026-01-01T00:00:00Z",
    "effectiveTo": "2026-12-01T00:00:00Z",
    "createdAt": "2026-01-01T00:00:00Z",
    "status": "CURRENT"
  }
]
```

---

## C5: Publish Rate (`POST /api/v1/admin/categories/{id}/rates`)

Publishes a new rate version or schedules a future rate version.

### Request Body

```json
{
  "hourlyRate": 350.00,
  "minimumHours": 1.5,
  "commissionPercent": 12.50,
  "effectiveFrom": "2026-12-01T00:00:00Z"
}
```

### Invariants & Validation Rules
- `hourlyRate`: `> 0.00` and `<= 100000.00`.
- `minimumHours`: `>= 0.5`, `<= 24.0`, and must be a multiple of 0.5 (e.g. 1.0, 1.5, 2.0).
- `commissionPercent`: `>= 0.00` and `<= 100.00`.
- `effectiveFrom`: Defaults to `NOW()` if omitted. If provided, must not be in the past (clock skew tolerance of 60 seconds).
- **Active & Inactive Categories Allowed**: Admins can publish or schedule rates (`hourlyRate`, `minimumHours`, `commissionPercent`) for both active and inactive (`active = false`) categories. Publishing a rate does not change the category's `active` flag, and customer/booking/KYC endpoints still exclude or reject inactive categories (`404 CATEGORY_NOT_FOUND` on customer catalog/bookings).
- **Rate Ordering Rule**: Any new rate must have an `effectiveFrom` strictly after all existing rate versions and scheduled rate versions; otherwise returns HTTP `400` (`RATE_EFFECTIVE_DATE_INVALID`).
- **Single Open Rate Invariant**: When an immediate or future rate is published, the preceding open rate's `effective_to` is atomically updated to match the new version's `effective_from`. At most one open-ended rate (`effective_to IS NULL`) exists per category, enforced by database constraint `uq_category_rates_single_open_rate`.
- **Concurrency Guard**: Synchronized via row-level locking on the category (`SELECT id FROM categories WHERE id = ? FOR UPDATE`). Verified under 8-thread concurrent execution.
- Auditing: Writes `action = 'CATEGORY_RATE_PUBLISHED'` with old and new rate metadata.

---

## C6: Delete Category (`DELETE /api/v1/admin/categories/{id}`)

Hard-deletes an unused category together with its `category_rates` rate history when it is not referenced by any `bookings`, `tasks`, or `helper_categories` rows.

### Responses
- `204 No Content`: Deletes any `category_rates` rows for the category, hard-deletes the category row, and writes audit log `action = 'CATEGORY_DELETED'`, `entity_type = 'categories'`, `entity_id = <category.id>` with metadata `name`, `active`, and `ratesDeleted`. Category name can be reused afterward.
- `404 Not Found` (`CATEGORY_NOT_FOUND`): Category ID does not exist.
- `409 Conflict` (`CATEGORY_IN_USE`): Returned with message `"Category is in use and cannot be deleted. Deactivate it instead."` if referenced by any of `bookings`, `tasks`, or `helper_categories` (checked via explicit queries under a `FOR UPDATE` row lock before any deletes, with `DataIntegrityViolationException` mapped to the same `409`). Both the category row and its rate rows remain intact.
- `401 Unauthorized` / `403 Forbidden`: Requires active `ADMIN` bearer token.

---

## Database Migration (`V9__add_catalog_indexes.sql`)

Migration V9 was added to enforce data integrity:
1. `uq_category_rates_single_open_rate`: Partial unique index on `category_rates (category_id) WHERE effective_to IS NULL`.
2. `uq_categories_name_lower`: Case-insensitive unique index on `categories (lower(name))`.

---

## Assumptions to Confirm with Team Lead

1. **Category Soft-Deactivation Policy**: When an active category is deactivated (`active = false`), existing approved helpers retain their category skill tags, and in-flight bookings continue to completion. New booking creation and customer dispatch for that category are prohibited (`404 CATEGORY_NOT_FOUND`), while admins may still update pricing (`POST /api/v1/admin/categories/{id}/rates`) on inactive categories before reactivating them.
2. **Scheduled Rate Transitions**: The current rate is evaluated dynamically using `effective_from <= NOW() AND (effective_to IS NULL OR effective_to > NOW())`. When the wall-clock time reaches a scheduled rate's `effective_from`, it automatically becomes `CURRENT` without requiring a scheduled cron background job.
3. **Admin Token Expiration**: Admin access tokens have a lifetime of 15 minutes (`900s`). When the token expires, the client frontend must use the refresh token endpoint (`POST /api/v1/admin/auth/refresh`) to obtain a fresh access token.
4. **Dashboard Historical Volume**: `payments.paid_at` is the authoritative timestamp for payment volume bucketing. For ledger entries, `created_at` is used.
