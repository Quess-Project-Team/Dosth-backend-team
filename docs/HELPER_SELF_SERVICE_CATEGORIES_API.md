# Helper Self-Service Categories API

## Overview

Approved, active helpers can view available service categories and update their own active category assignments without administrative approval. These endpoints live on `HelperMobileController` (`HelperMobileConfiguration.helperMobileSecurity`, `@Order(1)`), require `ROLE_HELPER`, always return `Cache-Control: no-store`, and are active regardless of `helper.workflows.enabled`.

- **Allowed actors**: `users.role = 'HELPER'`, `users.status = 'ACTIVE'`, `helper_profiles.approval_status = 'APPROVED'`.
- **Blocked actors**: `PENDING_APPROVAL`, `REJECTED`, `DRAFT`, `SUBMITTED`, `SUSPENDED` helpers (per `HelperMobileActor.requireOperationalHelper`), as well as `CUSTOMER` and `ADMIN` tokens (`403 Forbidden`). Unapproved KYC drafts (`DRAFT`/`REJECTED`) continue using `/api/v1/helpers/me/kyc/categories`.

---

## 1. Read Categories (`GET /api/v1/helpers/me/categories`)

Returns all active selectable categories (`available`) alongside the helper's currently assigned categories (`selected`, including any deactivated categories with `active: false` so clients can display and remove them before saving).

### Success Response (`200 OK`)
```json
{
  "available": [
    { "id": 1, "name": "House Cleaning", "active": true },
    { "id": 2, "name": "Errands", "active": true }
  ],
  "selected": [
    { "id": 1, "name": "House Cleaning", "active": true },
    { "id": 9, "name": "Legacy Category", "active": false }
  ]
}
```
- `available`: Active categories ordered by `display_order ASC, id ASC` (matching `GET /api/v1/categories`).
- `selected`: All categories currently in `helper_categories` for this helper ordered by `id ASC`.

### Error Responses
- **401 Unauthorized** (`AUTHENTICATION_FAILED` / `SESSION_EXPIRED`)
- **403 Forbidden** (`HELPER_NOT_ELIGIBLE`, `HELPER_ACCOUNT_SUSPENDED`, `HELPER_ACCOUNT_DEACTIVATED`, `HELPER_ACCOUNT_RESTRICTED`, or `FORBIDDEN`)

---

## 2. Update Categories (`PUT /api/v1/helpers/me/categories`)

Replaces the helper's selected categories using diff-based updates (unchanged categories retain their `added_at` timestamp). Adding an active category enables immediate matching and dispatch; removing a category stops future matching.

### Request Body (`application/json`)
```json
{
  "category_ids": [1, 2]
}
```

### Validation Rules
- `category_ids` must be a non-null JSON array containing **1 to 100** unique positive category IDs.
- All supplied category IDs must exist and have `categories.active = true` (clients must omit inactive categories when saving).
- Invalid payloads fail with **400 Bad Request**, `code: "VALIDATION_ERROR"`, and `fieldErrors: [{ "field": "category_ids", "message": "..." }]`.

### Removal Side Effects & Idempotency
- **Idempotency**: When the requested category set equals the helper's current set, returns `200 OK` with the current profile and writes no database or audit changes.
- **Offer Withdrawal**: When categories are removed, the helper's `PENDING` offers (`helper_job_offers`) for bookings in the removed categories are marked `WITHDRAWN` (`responded_at = now`). Because `WITHDRAWN` offers are excluded from the acceptance rate formula, the helper's `acceptance_rate` is unaffected.
- **Active Bookings & Reservations**: Existing `ASSIGNED`, `EN_ROUTE`, and `STARTED` bookings, `helper_booking_reservations`, and offers for kept categories are left untouched.
- **Audit Logging**: When changed, inserts an `audit_logs` record with `action = 'HELPER_SELF_CATEGORIES_UPDATED'`, `entity_type = 'HELPER'`, `entity_id = <helperId>`, and metadata `{ "added": [...], "removed": [...], "categoryIds": [...], "withdrawnOffers": <n> }`.

### Success Response (`200 OK`)
Returns the updated `HelperMobileDtos.Profile` payload (same schema as `GET /api/v1/helpers/me/profile`).
