# Admin Customer Management API

Base path: `/api/v1/admin/customers`

This document describes the backend implementation in this branch and calls out frontend contract gaps that still need a product/data decision. The supplied API requirement PDF and frontend handover both describe proposed examples; they do not override the existing database model or establish an account-creation policy.

## Authentication

Every endpoint below is protected by the existing JWT resource-server configuration and requires an `ADMIN` role:

```http
Authorization: Bearer <admin-access-token>
```

Unauthenticated requests receive `401`; authenticated `CUSTOMER` and `HELPER` roles receive `403`. The token must be an admin access token, not a refresh token.

## Implemented endpoints

| Method | Path | Purpose |
| --- | --- | --- |
| `GET` | `/api/v1/admin/customers` | List, search, filter, and paginate customers |
| `GET` | `/api/v1/admin/customers/summary` | Global customer counts |
| `GET` | `/api/v1/admin/customers/{id}` | Retrieve a customer |
| `PATCH` | `/api/v1/admin/customers/{id}` | Update the customer's full name |
| `PATCH` | `/api/v1/admin/customers/{id}/status` | Set an existing internal account status |
| `PATCH` | `/api/v1/admin/customers/{id}/block` | Set status to `SUSPENDED` |
| `PATCH` | `/api/v1/admin/customers/{id}/unblock` | Set status to `ACTIVE` |

There is no customer `POST` or `DELETE` endpoint. Creation is blocked pending confirmation of the authoritative email source and the invitation/OTP/onboarding policy. Customer deletion is out of scope.

## Listing, searching, filtering, and pagination

Example:

```http
GET /api/v1/admin/customers?page=0&size=20&search=Anita&status=ACTIVE&sortBy=fullName&direction=ASC
```

| Parameter | Default | Rules |
| --- | --- | --- |
| `page` | `0` | Zero-based; must be non-negative |
| `size` | `20` | From `1` to `100` |
| `search` | — | Optional trimmed substring, up to 100 characters; searches full name and phone |
| `status` | — | `ACTIVE`, `BLOCKED`, or `ALL`; omission and `ALL` mean no filter |
| `registeredFrom` | — | Inclusive UTC calendar date (`YYYY-MM-DD`) |
| `registeredTo` | — | Inclusive UTC calendar date (`YYYY-MM-DD`) |
| `sortBy` | `createdAt` | `createdAt`, `fullName`, `phone`, or `status` |
| `direction` | `DESC` | `ASC` or `DESC` |

For compatibility, the list filter also accepts the existing internal values `SUSPENDED` and `DEACTIVATED`. `BLOCKED` selects both internal non-active values. Filtering and search are performed in the database before pagination; sorting has an ID tie-breaker for deterministic page boundaries.

Example response (`200 OK`):

```json
{
  "content": [
    {
      "id": 10002,
      "fullName": "Anita Rao",
      "phone": "+910000000002",
      "status": "ACTIVE",
      "registeredAt": "2026-01-08T10:30:00Z"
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

The response preserves the existing `content/page` contract rather than changing it to the PDFs' illustrative `success/data` or `content/number` examples.

### Search limitation

The current schema stores customer phone in `users.phone` and full name in `customer_profiles.full_name`. Neither table has a customer email column, and no other authoritative customer-email store or relationship exists in the migrations/entities. Name and phone search are implemented. Email search cannot be implemented reliably until the team identifies the authoritative email source; no column or duplicate profile table has been invented.

## Summary

`GET /api/v1/admin/customers/summary` returns counts for all customer accounts, independent of list filters:

```json
{
  "totalCustomers": 250,
  "activeCustomers": 220,
  "blockedCustomers": 30
}
```

Counts are database-backed. `ACTIVE` includes internal `ACTIVE`; `BLOCKED` includes internal `SUSPENDED` and `DEACTIVATED`, matching the current summary query and the customer screen's two-state model.

## Details and profile update

`GET /{id}` returns the same customer object as a list item. Unknown IDs and IDs belonging to non-customers return `404`. `fullName` can be `null` if the profile row or name is absent.

`PATCH /{id}` accepts only a non-blank `fullName` with a maximum length of 150 characters:

```json
{ "fullName": "Anita Rao" }
```

Changes are recorded in the existing `audit_logs` table. The request does not accept phone, roles, passwords, payment information, or authentication secrets.

## Block and unblock

The action routes do not require a request body:

```http
PATCH /api/v1/admin/customers/10002/block
PATCH /api/v1/admin/customers/10002/unblock
```

Blocking changes the internal status to `SUSPENDED`; unblocking changes it to `ACTIVE`. The response presents `ACTIVE` for internal `ACTIVE` and `BLOCKED` for either non-active status. A repeated action that does not change the stored status does not create another status audit event. The existing generic `/status` route remains available and accepts `ACTIVE`, `SUSPENDED`, or `DEACTIVATED`; changes are audited.

The current backend does not define a separate transition policy for `DEACTIVATED`; the unblock route sets any non-active customer to `ACTIVE`. Product/engineering should confirm whether a deactivated customer may be reactivated this way.

**Access-control limitation:** the status update persists and is audited, but this codebase does not contain a customer authentication/session service that checks customer status on requests or revokes customer sessions. The team must confirm the required effect on existing access/refresh tokens before claiming that blocking immediately denies customer access.

## Actual customer response contract

The current response item is:

| Field | Backend type/behavior | Frontend handover difference |
| --- | --- | --- |
| `id` | `Long`, serialized as a JSON number | Matches `number` |
| `fullName` | String or `null` when no profile name exists | Handover types it as required `string` |
| `phone` | String | Matches |
| `registeredAt` | ISO-8601 offset date-time | Handover calls this `registrationDate`; frontend should map/rename |
| `status` | `ACTIVE` or `BLOCKED` | Matches customer screen values |
| `email` | Not returned; no authoritative persisted source found | Required by frontend type; integration is blocked pending decision |

Pagination is `content`, `page`, `size`, `totalElements`, `totalPages`, `first`, and `last`. The handover's suggested shape uses `content` and `number`; frontend code should map `page` to `number`, or the team should agree on a versioned contract change. The backend does not wrap responses in `success/data`.

## Errors

Errors use the existing `ApiError` response:

```json
{
  "timestamp": "2026-01-08T10:30:00Z",
  "status": 404,
  "code": "REQUEST_FAILED",
  "message": "Customer not found",
  "path": "/api/v1/admin/customers/99999"
}
```

Bean/type query-parameter validation returns `400` (`INVALID_PARAMETER`); invalid request bodies return `400` (`VALIDATION_ERROR`); malformed JSON returns `400` (`MALFORMED_REQUEST`). Unsupported status/sort values and invalid date ranges return `400` (`REQUEST_FAILED`) through the existing `ResponseStatusException` handler. Authentication/authorization failures return `401`/`403`. Unexpected errors return a safe `500` (`INTERNAL_ERROR`) response without exposing implementation details.

## Data sources and decisions still required

- Uses the existing `users`, `customer_profiles`, and `audit_logs` tables; no customer-specific migration is required.
- No email column/source exists in the inspected model. Do not enable email search, email output, duplicate-email validation, or customer creation until its authoritative source is confirmed.
- Do not create customers until the activation/invitation/OTP flow, duplicate policy, and creation status are confirmed. The existing schema has no customer email and the repository has no safe admin onboarding workflow.
- Confirm block effects on customer authentication, existing tokens, and active bookings.
- Confirm whether `DEACTIVATED` may be unblocked through this screen.
- The PDFs' sample response envelopes and pagination keys differ; this implementation keeps the existing backend response shape.
