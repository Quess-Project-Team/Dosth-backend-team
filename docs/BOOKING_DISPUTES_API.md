# DOSTH Booking Disputes API Specification (Customer & Helper)

## Overview
Customer and helper participants can report booking issues once a job has started (`STARTED`) as well as in `COMPLETED`, `PAID`, `DISPUTED`, and `CANCELLED` states. Raising a dispute does **not** alter `bookings.status`, block job completion, or block customer payment. Reports remain private between the reporter and administrators.

---

## 1. Raise a Dispute (`POST /api/v1/bookings/{id}/disputes`)

- **Authorization**:
  - When `helper.workflows.enabled=false` (default): `ROLE_CUSTOMER` (`booking.customer_id == callerId`).
  - When `helper.workflows.enabled=true`: `ROLE_CUSTOMER` or `ROLE_HELPER` (must be the booking's customer or assigned helper, and helper account must be `ACTIVE` and `APPROVED`).
- **Eligible Booking Statuses**: `STARTED`, `COMPLETED`, `PAID`, `DISPUTED`, `CANCELLED`.
- **Ineligible Booking Statuses**: `SEARCHING`, `ASSIGNED`, `EN_ROUTE`, `NO_HELPER`.
- **Active Uniqueness Rule**: At most one `OPEN` or `IN_REVIEW` dispute per `(booking_id, raised_by)`. Both parties can file independently, and a party can re-file after their previous dispute is `RESOLVED` or `REJECTED`.
- **Side Effects**: Stores `disputes` row (`status = OPEN`, `raised_at_booking_status`, `updated_at`) and appends `booking_events` entry (`event_type = 'dispute.created'`). Sends no notifications.

### Request Body (`application/json`)
```json
{
  "description": "Helper damaged kitchen tap while working",
  "category": "DAMAGE"
}
```

| Field | Type | Required | Rules |
|---|---|---|---|
| `description` | `String` | Yes | Non-blank, max 2000 characters |
| `category` | `String` | No | Defaults to `GENERAL`. Allowed: `GENERAL`, `SAFETY`, `BEHAVIOR`, `SERVICE_QUALITY`, `BILLING_OVERTIME`, `DAMAGE`, `OTHER` |

### Responses
- **When `helper.workflows.enabled=false`**: `201 Created` (empty body).
- **When `helper.workflows.enabled=true`**: `200 OK` `{ "id": 14 }`.
- **400 Bad Request** (`VALIDATION_ERROR`): Missing/too-long `description` or unknown `category` (`fieldErrors` lists failing field).
- **403 Forbidden** (`FORBIDDEN` / `HELPER_NOT_ELIGIBLE`): Caller is not the booking participant or account is ineligible.
- **404 Not Found** (`BOOKING_NOT_FOUND`): Booking does not exist.
- **409 Conflict**:
  - `DISPUTE_NOT_ELIGIBLE` (default mode) or `BOOKING_CONFLICT` (workflow mode): Booking status is not eligible.
  - `DISPUTE_EXISTS`: Caller already has an `OPEN` or `IN_REVIEW` dispute on this booking.

---

## 2. List Own Disputes for a Booking (`GET /api/v1/bookings/{id}/disputes`)

- **Authorization**: `ROLE_CUSTOMER` or `ROLE_HELPER` (participant on booking `{id}` only), active regardless of `helper.workflows.enabled`.
- **Privacy Guarantee**: Returns only disputes raised by the authenticated caller on booking `{id}`. `resolution` and `resolvedAt` are returned as `null` until `status` is `RESOLVED` or `REJECTED`.

### Success Response (`200 OK`)
```json
[
  {
    "id": 14,
    "status": "OPEN",
    "category": "DAMAGE",
    "description": "Helper damaged kitchen tap while working",
    "resolution": null,
    "resolvedAt": null,
    "createdAt": "2026-12-23T09:15:00Z",
    "raisedAtBookingStatus": "STARTED"
  }
]
```

### Error Responses
- **401 Unauthorized**: Missing or invalid bearer token.
- **403 Forbidden** (`FORBIDDEN`): Non-participant, admin role, or inactive account.
- **404 Not Found** (`BOOKING_NOT_FOUND`): Booking does not exist.
