# DOSTH Admin Bookings & Disputes API Specification

## Overview
This document specifies the administrative endpoints for viewing, searching, and investigating bookings, as well as managing and resolving customer and helper disputes.

All endpoints in this specification require administrative authorization:
- **Authorization**: `Bearer <adminAccessToken>`
- **Role Requirement**: `ROLE_ADMIN`
- **Base URL**: `/api/v1/admin`

---

## 1. Endpoints Summary

| ID | Method | Path | Summary |
|---|---|---|---|
| **API086** | `GET` | `/api/v1/admin/bookings` | Search, filter, and paginate bookings |
| **API087** | `GET` | `/api/v1/admin/bookings/{id}` | Full booking lifecycle and evidence for investigation |
| **API088** | `GET` | `/api/v1/admin/disputes` | Dispute queue with aggregated status counts |
| **API089** | `GET` | `/api/v1/admin/disputes/{id}` | Dispute detail with timeline and evidence pack |
| **API090** | `PATCH` | `/api/v1/admin/disputes/{id}` | Update dispute status and record resolution outcome |

---

## 2. API086: List Bookings (`GET /api/v1/admin/bookings`)

### Description
Search, filter, and paginate bookings across the system. 
- **Privacy Guarantee**: Search results strictly omit customer exact addresses, geocoordinates (`pickup_lat`, `pickup_lon`), helper exact locations, customer/helper phone numbers, and job start/end verification OTPs.
- **Ordering**: Strict `created_at DESC, id DESC`.
- **Audit Rule**: This read endpoint performs zero writes to `audit_logs` or any table.

### Query Parameters

| Parameter | Type | Required | Default | Validation & Description |
|---|---|---|---|---|
| `status` | `String` | No | - | Filter by status (`SEARCHING`, `ASSIGNED`, `EN_ROUTE`, `STARTED`, `COMPLETED`, `PAID`, `CANCELLED`, `NO_HELPER`, `DISPUTED`). |
| `categoryId` | `Long` | No | - | Filter by category ID. |
| `customerId` | `Long` | No | - | Filter by customer user ID. |
| `helperId` | `Long` | No | - | Filter by helper user ID. |
| `from` | `String` (ISO Date) | No | - | Start date (inclusive, Kolkata timezone). Format: `YYYY-MM-DD`. |
| `to` | `String` (ISO Date) | No | - | End date (inclusive, Kolkata timezone). Format: `YYYY-MM-DD`. Must be >= `from`. Range <= 366 days. |
| `page` | `Integer` | No | `0` | Page index (0-based, >= 0). |
| `size` | `Integer` | No | `20` | Page size (1 to 100). |

### Success Response (`200 OK`)
```json
{
  "content": [
    {
      "id": 101,
      "bookingCode": "BK-2026-101",
      "status": "COMPLETED",
      "createdAt": "2026-11-19T08:30:00Z",
      "categoryId": 1,
      "categoryName": "House Cleaning",
      "customerId": 42,
      "customerName": "Pooja Verma",
      "helperId": 88,
      "helperName": "Ramesh Kumar",
      "city": "Bengaluru",
      "pricingSnapshot": {
        "baseRatePerHour": 250.00,
        "minimumHours": 2,
        "commissionPercentage": 10.00
      },
      "billing": {
        "billableMinutes": 120,
        "totalCustomerAmount": 500.00,
        "platformCommissionAmount": 50.00,
        "helperEarningsAmount": 450.00
      },
      "paymentStatus": "SUCCESS"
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

### Error Responses
- **400 Bad Request** (`INVALID_DATE_RANGE`): `from` is after `to` or span exceeds 366 days.
- **401 Unauthorized**: Missing or expired bearer token.
- **403 Forbidden**: Token lacks `ROLE_ADMIN`.

---

## 3. API087: Booking Detail & Lifecycle (`GET /api/v1/admin/bookings/{id}`)

### Description
Retrieve the full booking lifecycle and operational evidence pack for an investigation.
- **Privacy Guarantee**: Customer and helper phone numbers are strictly masked (`+91 98***** 12`). OTP codes are redacted. Event metadata undergoes automated redaction for sensitive keys.
- **Audit Rule**: Zero writes to `audit_logs` or any table.

### Path Parameters
- `id` (`Long`): Booking ID.

### Success Response (`200 OK`)
```json
{
  "id": 101,
  "bookingCode": "BK-2026-101",
  "status": "COMPLETED",
  "createdAt": "2026-11-19T08:00:00Z",
  "updatedAt": "2026-11-19T10:30:00Z",
  "category": {
    "id": 1,
    "name": "House Cleaning"
  },
  "customer": {
    "userId": 42,
    "fullName": "Pooja Verma",
    "maskedPhone": "+91 98***** 12"
  },
  "helper": {
    "userId": 88,
    "fullName": "Ramesh Kumar",
    "maskedPhone": "+91 97***** 44"
  },
  "location": {
    "city": "Bengaluru",
    "latitude": 12.9716,
    "longitude": 77.5946,
    "addressText": "Flat 302, Palm Heights, Koramangala"
  },
  "pricingSnapshot": {
    "baseRatePerHour": 250.00,
    "minimumHours": 2,
    "commissionPercentage": 10.00
  },
  "sessions": [
    {
      "id": 50,
      "sessionState": "COMPLETED",
      "startedAt": "2026-11-19T08:30:00Z",
      "endedAt": "2026-11-19T10:30:00Z",
      "actualMinutes": 120
    }
  ],
  "billingRecord": {
    "id": 31,
    "billableMinutes": 120,
    "totalCustomerAmount": 500.00,
    "platformCommissionAmount": 50.00,
    "helperEarningsAmount": 450.00,
    "createdAt": "2026-11-19T10:31:00Z"
  },
  "payments": [
    {
      "id": 12,
      "status": "SUCCESS",
      "amount": 500.00,
      "paidAt": "2026-11-19T10:32:00Z",
      "gatewayTransactionId": "pay_test_998877",
      "feeAmount": 10.00,
      "feeTaxAmount": 1.80
    }
  ],
  "timeline": [
    {
      "id": 1,
      "status": "SEARCHING",
      "comment": "Booking created by customer",
      "createdAt": "2026-11-19T08:00:00Z",
      "metadata": {}
    },
    {
      "id": 2,
      "status": "ASSIGNED",
      "comment": "Helper accepted booking",
      "createdAt": "2026-11-19T08:05:00Z",
      "metadata": {}
    },
    {
      "id": 3,
      "status": "COMPLETED",
      "comment": "Session completed",
      "createdAt": "2026-11-19T10:30:00Z",
      "metadata": {}
    }
  ],
  "ratings": [
    {
      "id": 9,
      "raterUserId": 42,
      "raterRole": "CUSTOMER",
      "targetUserId": 88,
      "ratingValue": 5,
      "reviewText": "Great work!",
      "createdAt": "2026-11-19T10:35:00Z"
    }
  ],
  "disputes": []
}
```

### Error Responses
- **401 Unauthorized**: Missing or expired admin token.
- **403 Forbidden**: Token lacks `ROLE_ADMIN`.
- **404 Not Found** (`BOOKING_NOT_FOUND`): Booking does not exist.

---

## 4. API088: Dispute Queue (`GET /api/v1/admin/disputes`)

### Description
View the operational queue of open, under-review, and closed disputes.
- **Status Counts**: Returns top-level `statusCounts` for all 4 states (`OPEN`, `IN_REVIEW`, `RESOLVED`, `REJECTED`) irrespective of the pagination slice.
- **Ordering**: Strict `created_at DESC, id DESC`.
- **Reason Truncation**: `reasonSummary` is capped at 200 characters for list readability. Full reason is provided in detail view (API089).

### Query Parameters

| Parameter | Type | Required | Default | Validation & Description |
|---|---|---|---|---|
| `status` | `String` | No | - | Filter by dispute status (`OPEN`, `IN_REVIEW`, `RESOLVED`, `REJECTED`). |
| `raisedByRole` | `String` | No | - | Filter by role (`CUSTOMER` or `HELPER`). |
| `category` | `String` | No | - | Filter by dispute category (`GENERAL`, `SAFETY`, `BEHAVIOR`, `SERVICE_QUALITY`, `BILLING_OVERTIME`, `DAMAGE`, `OTHER`). |
| `bookingId` | `Long` | No | - | Filter by booking ID. |
| `page` | `Integer` | No | `0` | Page index (>= 0). |
| `size` | `Integer` | No | `20` | Page size (1 to 100). |

### Success Response (`200 OK`)
```json
{
  "content": [
    {
      "id": 14,
      "bookingId": 101,
      "status": "OPEN",
      "raisedBy": {
        "userId": 42,
        "role": "CUSTOMER",
        "fullName": "Pooja Verma"
      },
      "reasonSummary": "Helper left 30 minutes early before completing the cleaning tasks.",
      "createdAt": "2026-11-19T11:00:00Z",
      "updatedAt": "2026-11-19T11:00:00Z",
      "resolvedAt": null,
      "bookingStatus": "STARTED",
      "categoryName": "House Cleaning",
      "category": "SERVICE_QUALITY",
      "raisedAtBookingStatus": "STARTED"
    }
  ],
  "page": 0,
  "size": 20,
  "totalElements": 1,
  "totalPages": 1,
  "first": true,
  "last": true,
  "statusCounts": {
    "OPEN": 1,
    "IN_REVIEW": 0,
    "RESOLVED": 4,
    "REJECTED": 2
  }
}
```

---

## 5. API089: Dispute Detail (`GET /api/v1/admin/disputes/{id}`)

### Description
Retrieve comprehensive detail on a specific dispute, including full reason, full resolution notes, allowed state transitions, and the entire evidence pack (booking sessions, payments, billing, and ratings).

### Path Parameters
- `id` (`Long`): Dispute ID.

### State Transition Model (`allowedNextStatuses`)
- **`OPEN`** &rarr; `["IN_REVIEW", "RESOLVED", "REJECTED"]`
- **`IN_REVIEW`** &rarr; `["RESOLVED", "REJECTED"]`
- **`RESOLVED`** &rarr; `[]` (Terminal, immutable)
- **`REJECTED`** &rarr; `[]` (Terminal, immutable)

### Success Response (`200 OK`)
(See also [BOOKING_DISPUTES_API.md](BOOKING_DISPUTES_API.md) for customer/helper creation and participant read contracts.)

```json
{
  "dispute": {
    "id": 14,
    "bookingId": 101,
    "status": "OPEN",
    "reason": "Helper left 30 minutes early before completing the cleaning tasks.",
    "resolution": null,
    "resolvedBy": null,
    "resolvedAt": null,
    "createdAt": "2026-11-19T11:00:00Z",
    "raisedBy": {
      "userId": 42,
      "role": "CUSTOMER",
      "fullName": "Pooja Verma"
    },
    "category": "SERVICE_QUALITY",
    "raisedAtBookingStatus": "STARTED"
  },
  "allowedNextStatuses": ["IN_REVIEW", "RESOLVED", "REJECTED"],
  "booking": {
    "id": 101,
    "status": "STARTED",
    "bookingType": "INSTANT",
    "category": { "id": 1, "name": "House Cleaning" }
  },
  "customer": {
    "id": 42,
    "fullName": "Pooja Verma",
    "maskedPhone": "+91******1234"
  },
  "helper": {
    "id": 88,
    "fullName": "Ramesh Kumar",
    "maskedPhone": "+91******5678",
    "approvalStatus": "APPROVED"
  },
  "evidence": {
    "timeline": [],
    "jobSession": null,
    "bill": null,
    "payments": [],
    "ratings": [],
    "otherDisputes": []
  }
}
```

---

## 6. API090: Update Dispute (`PATCH /api/v1/admin/disputes/{id}`)

### Description
Transition a dispute to a new status and record the resolution outcome notes.
- **Allowed Transitions**:
  - `OPEN` &rarr; `IN_REVIEW`, `RESOLVED`, or `REJECTED`
  - `IN_REVIEW` &rarr; `RESOLVED` or `REJECTED`
- **Terminal State Immutability**: Any attempt to modify a `RESOLVED` or `REJECTED` dispute returns `409 Conflict` (`DISPUTE_ALREADY_CLOSED`).
- **Required Fields on Resolution**: When moving to `RESOLVED` or `REJECTED`, `outcome` is mandatory (non-blank, 10 to 2000 chars).
- **Concurrency Protection**: `expectedStatus` is optional. If supplied and it differs from the current status, or if the status changes concurrently, returns `409 Conflict` (`DISPUTE_CONFLICT`).
- **Audit Logging**: Emits an administrative audit log entry (`DISPUTE_STATUS_CHANGED`) recording old status, new status, resolution length, and dispute ID.
- **Scope Restriction**: This endpoint records STATUS and OUTCOME only. It does **not** move money, issue refunds, alter `booking.status`, touch `ledger_entries`, or send notifications.

### Request Body
```json
{
  "status": "RESOLVED",
  "outcome": "Customer confirmed helper returned and completed remaining tasks satisfactorily.",
  "expectedStatus": "OPEN"
}
```

### Success Response (`200 OK`)
```json
{
  "id": 14,
  "bookingId": 101,
  "status": "RESOLVED",
  "resolution": "Customer confirmed helper returned and completed remaining tasks satisfactorily.",
  "resolvedBy": 1,
  "resolvedAt": "2026-11-19T11:45:00Z",
  "updatedAt": "2026-11-19T11:45:00Z"
}
```

### Error Responses
- **400 Bad Request** (`VALIDATION_ERROR`): Unknown enum status.
- **409 Conflict** (`DISPUTE_TRANSITION_INVALID`): Illegal status transition (e.g. `IN_REVIEW` &rarr; `OPEN`).
- **400 Bad Request** (`VALIDATION_ERROR`): Outcome missing or shorter than 10 characters when resolving or rejecting.
- **409 Conflict** (`DISPUTE_ALREADY_CLOSED`): Attempting to update an already terminal dispute.
- **409 Conflict** (`DISPUTE_CONFLICT`): `expectedStatus` does not match the current database status.
- **404 Not Found** (`DISPUTE_NOT_FOUND`): Dispute does not exist.

## Assumptions to confirm with the team lead

- Phones are masked as +91******1234; admin booking detail returns no coordinates.
- Dispute close records status and outcome only: no money movement, refunds, booking status change or notifications.
- RESOLVED and REJECTED are terminal (409 DISPUTE_ALREADY_CLOSED).
- expectedStatus is optional; the conditional UPDATE protects against concurrent changes either way (409 DISPUTE_CONFLICT).
- Validation errors on /api/v1/admin/** return 400 VALIDATION_ERROR with a message but fieldErrors null, because GlobalExceptionHandler fills fieldErrors only for /api/v1/auth/**. Changing it needs a team decision.
