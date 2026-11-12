# Admin Customer Management API

Base path: `/api/v1/admin/customers`

All endpoints require an unexpired Admin **access** token:

```http
Authorization: Bearer <accessToken>
```

The existing security configuration rejects unauthenticated callers with `401` and authenticated non-admin roles with `403`.

## Endpoints

| Method | Path | Purpose |
| --- | --- | --- |
| `GET` | `/api/v1/admin/customers` | List and filter customers |
| `GET` | `/api/v1/admin/customers/{id}` | Retrieve one customer |
| `PATCH` | `/api/v1/admin/customers/{id}` | Change the customer's full name |
| `PATCH` | `/api/v1/admin/customers/{id}/status` | Change account status |

Customer creation is not exposed: the repository has no customer OTP-registration or verification workflow to safely delegate. Physical deletion is not exposed because there is no approved deletion policy and user IDs are referenced by bookings, payments, and audit history. Customer booking details are not included because no Booking domain implementation is present on this baseline.

## Listing

Supported query parameters:

| Parameter | Default | Rules |
| --- | --- | --- |
| `page` | `0` | Zero-based, must be non-negative |
| `size` | `20` | From `1` to `100` |
| `search` | — | Optional substring match against full name or phone; up to 100 characters |
| `status` | — | `ACTIVE`, `SUSPENDED`, or `DEACTIVATED` |
| `registeredFrom` | — | Inclusive calendar date, `YYYY-MM-DD` |
| `registeredTo` | — | Inclusive calendar date, `YYYY-MM-DD` |
| `sortBy` | `createdAt` | `createdAt`, `fullName`, `phone`, or `status` |
| `direction` | `DESC` | `ASC` or `DESC` |

Registration-date boundaries are evaluated in UTC. Unsupported sort fields and invalid date ranges return `400`; sorting is selected from a fixed allowlist.

Example:

```http
GET /api/v1/admin/customers?page=0&size=20&search=Anita&status=ACTIVE&registeredFrom=2026-01-01&registeredTo=2026-01-31&sortBy=fullName&direction=ASC
```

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

## Retrieve and update

`GET /{id}` returns the same customer object as an item in the listing. Unknown IDs and IDs belonging to non-customers return `404`.

`PATCH /{id}` only accepts a non-blank `fullName` (maximum 150 characters):

```json
{ "fullName": "Anita Rao" }
```

The endpoint does not accept phone, roles, passwords, payment information, or verification secrets. Successful changes are written to the existing `audit_logs` table.

`PATCH /{id}/status` accepts one of the existing account statuses:

```json
{ "status": "SUSPENDED" }
```

The supported status values are `ACTIVE`, `SUSPENDED`, and `DEACTIVATED`. Status changes are written to `audit_logs`; no separate transition graph exists in the current schema or services.

## Errors

Errors use the existing `ApiError` shape:

```json
{
  "timestamp": "2026-01-08T10:30:00Z",
  "status": 404,
  "code": "REQUEST_FAILED",
  "message": "Customer not found",
  "path": "/api/v1/admin/customers/99999"
}
```

Invalid query parameters return `400` with code `INVALID_PARAMETER`; invalid request bodies return `400` with code `VALIDATION_ERROR`. Authentication and authorization failures return `401` and `403`.

## Data and integration limitations

- Uses existing `users`, `customer_profiles`, and `audit_logs` tables; no migration is required.
- Profile display name can be absent (`fullName: null`) when no `customer_profiles` row exists.
- There is no customer create/delete API and no booking summary in this implementation.
