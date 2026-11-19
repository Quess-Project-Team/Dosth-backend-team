# DOSTH Admin Reports & Audit Logs API Specification

## Overview
This document specifies the administrative endpoints for generating business reporting datasets (in JSON or CSV formats) and querying the administrative audit trail.

All endpoints in this specification require administrative authorization:
- **Authorization**: `Bearer <adminAccessToken>`
- **Role Requirement**: `ROLE_ADMIN`
- **Base URL**: `/api/v1/admin`

---

## 1. Endpoints Summary

| ID | Method | Path | Summary |
|---|---|---|---|
| **API092** | `GET` | `/api/v1/admin/reports` | Business reporting datasets (JSON / CSV) |
| **API093** | `GET` | `/api/v1/admin/audit-logs` | Administrative audit log query and redaction |

---

## 2. API092: Reporting Datasets (`GET /api/v1/admin/reports`)

### Description
Generates aggregated reporting datasets across financial summaries, booking lifecycle distributions, category metrics, helper performance, and payment anomalies.
- **Formats**: Supports `format=json` (default) and `format=csv`.
- **CSV Security**: Features automated CSV Injection Protection (RFC-4180). Any cell beginning with unsafe formula trigger characters (`=`, `+`, `-`, `@`, `\t`, `\r`) is safely prefixed with a single quote (`'`).
- **CSV Size Limit**: Capped at 50,000 rows. Exceeding this limit returns `400 Bad Request` (`REPORT_TOO_LARGE`).
- **Timezone**: All date-trunc and day boundary calculations use Asia/Kolkata (`UTC+05:30`).
- **Audit Rule**: Zero writes to `audit_logs` or any table.

### Query Parameters

| Parameter | Type | Required | Default | Description |
|---|---|---|---|---|
| `type` | `String` | Yes | - | Report type: `REVENUE_SUMMARY`, `BOOKINGS_SUMMARY`, `CATEGORY_PERFORMANCE`, `HELPER_PERFORMANCE`, `PAYMENT_RECONCILIATION`. |
| `from` | `String` (ISO Date) | No | 30 days ago | Start date `YYYY-MM-DD` (inclusive). |
| `to` | `String` (ISO Date) | No | Today | End date `YYYY-MM-DD` (inclusive). Span <= 366 days. |
| `groupBy` | `String` | No | `day` | Grouping period: `day`, `week`, or `month`. |
| `format` | `String` | No | `json` | Output format: `json` or `csv`. |
| `categoryId`| `Long` | No | - | Scope `CATEGORY_PERFORMANCE` to a specific category. |
| `helperId`  | `Long` | No | - | Scope `HELPER_PERFORMANCE` to a specific helper user ID. |
| `page`      | `Integer`| No | `0` | Page index (for paginated datasets: `HELPER_PERFORMANCE`, `PAYMENT_RECONCILIATION`). |
| `size`      | `Integer`| No | `20` | Page size (1 to 100). |

---

### Report Types & Schemas

#### A. `REVENUE_SUMMARY`
Tracks gross customer payments, platform commissions, payment gateway processing fees, and net helper earnings.
```json
{
  "reportType": "REVENUE_SUMMARY",
  "generatedAt": "2026-11-19T10:00:00Z",
  "timezone": "Asia/Kolkata",
  "data": {
    "periods": [
      {
        "period": "2026-11-18",
        "paymentsSucceeded": 10,
        "grossCollected": 5000.00,
        "platformCommission": 500.00,
        "gatewayFees": 118.00,
        "helperEarnings": 4500.00,
        "averageBookingValue": 500.00
      }
    ],
    "totals": {
      "paymentsSucceeded": 10,
      "grossCollected": 5000.00,
      "platformCommission": 500.00,
      "gatewayFees": 118.00,
      "helperEarnings": 4500.00,
      "averageBookingValue": 500.00
    }
  },
  "definitions": {
    "grossCollected": "Sum of successful payments (customer total)",
    "platformCommission": "Sum of PLATFORM_COMMISSION ledger entries",
    "gatewayFees": "Sum of gateway fee and fee tax amounts",
    "helperEarnings": "Sum of HELPER_EARNING ledger entries"
  }
}
```

#### B. `BOOKINGS_SUMMARY`
Tracks booking counts and status distribution across time periods.
- `completionRate` is calculated as `(COMPLETED + PAID) / (created - CANCELLED - NO_HELPER)`.
```json
{
  "reportType": "BOOKINGS_SUMMARY",
  "generatedAt": "2026-11-19T10:00:00Z",
  "timezone": "Asia/Kolkata",
  "data": {
    "periods": [
      {
        "period": "2026-11-18",
        "created": 12,
        "completed": 10,
        "completionRate": 0.9091,
        "byStatus": {
          "SEARCHING": 0,
          "ASSIGNED": 0,
          "EN_ROUTE": 0,
          "STARTED": 0,
          "COMPLETED": 2,
          "PAID": 8,
          "CANCELLED": 1,
          "NO_HELPER": 0,
          "DISPUTED": 1
        }
      }
    ]
  }
}
```

#### C. `CATEGORY_PERFORMANCE`
Itemizes booking volume, completed jobs, gross GMV, commission generated, and average billable duration per category.
```json
{
  "reportType": "CATEGORY_PERFORMANCE",
  "generatedAt": "2026-11-19T10:00:00Z",
  "timezone": "Asia/Kolkata",
  "data": {
    "categories": [
      {
        "categoryId": 1,
        "categoryName": "House Cleaning",
        "bookings": 45,
        "completed": 40,
        "grossCollected": 22500.00,
        "commission": 2250.00,
        "avgBillableMinutes": 120.00
      }
    ]
  }
}
```

#### D. `HELPER_PERFORMANCE`
Aggregates jobs completed, total helper earnings, ratings, and acceptance rate per registered helper.
```json
{
  "reportType": "HELPER_PERFORMANCE",
  "generatedAt": "2026-11-19T10:00:00Z",
  "timezone": "Asia/Kolkata",
  "data": {
    "helpers": [
      {
        "helperId": 88,
        "name": "Ramesh Kumar",
        "completedJobs": 24,
        "helperEarnings": 10800.00,
        "ratingAverage": 4.85,
        "ratingCount": 20,
        "acceptanceRate": 0.92,
        "approvalStatus": "APPROVED"
      }
    ],
    "page": 0,
    "size": 20
  }
}
```

#### E. `PAYMENT_RECONCILIATION`
Identifies payment discrepancies and state anomalies:
1. `MISSING_LEDGER_ENTRIES`: `SUCCESS` payment has no corresponding `ledger_entries`.
2. `LEDGER_AMOUNT_MISMATCH`: Payment amount != `CUSTOMER_PAYMENT` ledger amount.
3. `BOOKING_NOT_PAID`: `SUCCESS` payment exists, but booking is not marked `PAID`.
4. `UNPAID_PAID_BOOKING`: Booking marked `PAID`, but no `SUCCESS` payment exists.
5. `STUCK_PAYMENT`: Payment created > 24 hours ago in `CREATED` or `PENDING` state.
```json
{
  "reportType": "PAYMENT_RECONCILIATION",
  "generatedAt": "2026-11-19T10:00:00Z",
  "timezone": "Asia/Kolkata",
  "data": {
    "items": [
      {
        "paymentId": 401,
        "bookingId": 201,
        "issueCode": "MISSING_LEDGER_ENTRIES",
        "expected": "ledger_entries >= 1",
        "actual": "0 entries found"
      }
    ],
    "page": 0,
    "size": 20
  }
}
```

---

## 3. API093: Query Audit Logs (`GET /api/v1/admin/audit-logs`)

### Description
Enables administrative auditing of system actions and changes across the application.
- **Actor Resolution**: Joins `users` and `customer_profiles` / `helper_profiles` to present actor full names and user roles alongside IDs. System operations (`actor_user_id IS NULL`) are presented with `actorName: "SYSTEM"`.
- **Ordering**: Strict `created_at DESC, id DESC`.
- **Zero-Write Guarantee**: Querying audit logs is read-only and emits zero writes to `audit_logs`.

### Privacy & Redaction Guarantees
All metadata objects undergo strict multi-layered redaction prior to serialization:
1. **Sensitive Key Redaction**: Any JSON key matching `password`, `secret`, `token`, `totp`, `hash`, `otp`, `apiKey`, `key`, `credential`, `cvv`, `auth` is replaced with `"[REDACTED]"`.
2. **PII Masking**:
   - Phone numbers matching `^\+?[0-9]{10,13}$` are masked as `+91 98***** 12`.
   - Email addresses matching `^[^@]+@[^@]+\.[^@]+$` are masked as `a***@example.com`.
3. **Payload Capping**:
   - Individual strings longer than 500 characters are truncated with `... [TRUNCATED]`.
   - Serialized JSON metadata payloads exceeding 8,192 bytes (8 KB) are replaced with `{"truncated": true}`.
4. **Non-JSON Raw Fallback**: Non-JSON string payloads are regex-scanned and sanitized.

### Query Parameters

| Parameter | Type | Required | Default | Description |
|---|---|---|---|---|
| `actorUserId` | `Long` | No | - | Filter by actor user ID. |
| `action` | `String` | No | - | Filter by audit action (e.g. `CATEGORY_CREATED`, `DISPUTE_STATUS_CHANGED`). |
| `targetType` | `String` | No | - | Filter by target entity type (e.g. `CATEGORY`, `DISPUTE`, `BOOKING`). |
| `targetId` | `String` | No | - | Filter by target entity ID. |
| `from` | `String` (ISO Date) | No | 30 days ago | Start date `YYYY-MM-DD` (inclusive). |
| `to` | `String` (ISO Date) | No | Today | End date `YYYY-MM-DD` (inclusive). Span <= 366 days. |
| `page` | `Integer` | No | `0` | Page index (>= 0). |
| `size` | `Integer` | No | `20` | Page size (1 to 100). |

### Success Response (`200 OK`)
```json
{
  "content": [
    {
      "id": 95,
      "actor": {
        "userId": 1,
        "name": "Super Admin",
        "role": "ADMIN"
      },
      "action": "DISPUTE_STATUS_CHANGED",
      "targetType": "DISPUTE",
      "targetId": "14",
      "metadata": {
        "previousStatus": "OPEN",
        "newStatus": "RESOLVED",
        "resolutionLength": 82
      },
      "ipAddress": "127.0.0.1",
      "userAgent": "PostmanRuntime/7.42.0",
      "createdAt": "2026-11-19T11:45:00Z"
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
- **400 Bad Request** (`INVALID_PARAMETER`): Invalid pagination (page < 0, size not 1-100) or date range (from > to, span > 366 days).
- **401 Unauthorized**: Missing or expired admin token.
- **403 Forbidden**: Token lacks `ROLE_ADMIN`.

## Assumptions to confirm with the team lead

- Datasets are the five types in this document; CSV export is in scope with a 50,000 row cap (400 REPORT_TOO_LARGE).
- completionRate = (COMPLETED + PAID) / (created - CANCELLED - NO_HELPER); null when the denominator is 0.
- Redaction keys: password|passwd|secret|token|hash|otp|totp|recovery|authorization|api[_-]?key|private|card|cvv; emails and phone numbers are masked.
- When audit metadata exceeds 8 KB the response is {"truncated": true, "preview": "<first 1024 bytes of redacted JSON>"}.
- Audit-log query validation uses INVALID_PARAMETER (400); report validation uses REPORT_RANGE_INVALID and VALIDATION_ERROR.
- Reading audit logs is not itself audited, to avoid unbounded self-generated audit rows.
- Same fieldErrors-null note as above.
