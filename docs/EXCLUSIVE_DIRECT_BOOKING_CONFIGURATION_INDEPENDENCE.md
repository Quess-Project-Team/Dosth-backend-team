# Exclusive Direct Booking — Configuration Independence

## Overview

Customers can discover and book a specific eligible Helper directly (`assignmentMode: "DIRECT"`, `selectedHelperId: <id>`) without requiring an Admin to manually create or publish a Service Configuration for every category/task pair.

When an active published Service Configuration exists for `(categoryId, taskId)`, it remains authoritative (including when `supports_instant = false` — fallback pricing **never** overrides an explicit published configuration).

When no active published Service Configuration exists, the backend resolves authoritative `HOURLY` fallback pricing (`pricing_source = 'CATEGORY_RATE_FALLBACK'`) from:

- An active `categories` row and active `tasks` row belonging to that category.
- A currently effective `category_rates` row with `hourly_rate > 0`, `0 < minimum_hours <= 24`, and `0 <= commission_percent <= 100`.
- `dynamic.booking.pricing-approved=true`.
- Valid `payment.gateway.currency` (3 uppercase letters) and `payment.fee.estimate-percent` / `gst-percent-on-fee` in `[0, 100]`.

## Schema Change (`V27`)

`src/main/resources/db/migration/V27__allow_configuration_independent_direct_quotes.sql`:

- Adds `pricing_source varchar(30) NOT NULL DEFAULT 'SERVICE_CONFIGURATION'` with check constraint `IN ('SERVICE_CONFIGURATION', 'CATEGORY_RATE_FALLBACK')`.
- Drops `NOT NULL` from `dynamic_booking_quotes.configuration_id` and `revision_id` while retaining the composite foreign key to `service_configuration_revisions(configuration_id, id)`.
- Enforces nullability consistency: both IDs non-null for `SERVICE_CONFIGURATION`, both IDs null for `CATEGORY_RATE_FALLBACK`.
- Restricts `CATEGORY_RATE_FALLBACK` quotes to `pricing_model = 'HOURLY'` and `booking_mode = 'INSTANT'`.
- Updates `protect_dynamic_quote_snapshot()` so `pricing_source` is also immutable.

Previously applied migrations (`V1`–`V26`) are unchanged.

## Backend Components Changed

| Component | Change |
| --- | --- |
| `DirectBookingFallbackPricing` | New resolver checking published state, valid policy, active `category_rates`, and generating canonical `HOURLY` fallback definition (`schemaVersion = 1`) that passes `ServiceConfigurationValidator`. |
| `DirectBookingEligibility` | Overloaded `requireEligible(..., Long configurationId, ...)` supporting nullable `configurationId`; when `null`, validates helper/account/KYC/category/task/no-active-published-config/online/GPS/PostGIS/busy checks. |
| `CustomerEligibleHelpersService` | Computes `directBookingEligible` via `DirectBookingFallbackPricing.isDirectBookingAvailable(...)`. |
| `CustomerCatalogRepository` | Removed mandatory `INNER JOIN service_configurations` from `listEligibleTasksForHelper(...)`. |
| `CustomerCatalogService` | Filters `listTasks(categoryId, helperId)` through `DirectBookingFallbackPricing.isDirectBookingAvailable(...)`. |
| `CustomerServiceConfigurationController` | Supports optional `?assignmentMode=DIRECT` on `GET /api/v1/categories/{category}/tasks/{task}/form-config` returning canonical `HOURLY` fallback when unpublished while keeping default `404` for normal/AUTOMATIC requests. |
| `BookingQuoteService` | Supports `INSTANT` + `DIRECT` fallback quote creation with `pricing_source = 'CATEGORY_RATE_FALLBACK'` and `configuration_id = revision_id = NULL`. `read()` uses `LEFT JOIN` and invalidates fallback quotes with `QUOTE_STALE` if an Admin subsequently publishes a configuration. |
| `BookingConfirmationService` | Skips `service_configurations FOR SHARE` lock when `configuration_id` is `NULL` while preserving category/task locks, re-validation via `quotes.read()`, re-pricing, direct helper pinning, and `requestDirectDispatch()`. |
| `HelperDispatchService` | Uses `LEFT JOIN` to active currently-published `service_configurations` / `service_configuration_revisions` in `requireDirectTaskEligible()` so draft-only or missing configurations do not block direct dispatch or acceptance. |
| `CustomerPreviousHelpersService` | Uses `LEFT JOIN` in `eligibleCategories()` so active tasks without a published configuration remain bookable when valid fallback pricing exists (`configurationId = null`, `schemaVersion = 1`). |

## Exclusivity Invariants

- Confirmation pins `bookings.assignment_mode = 'DIRECT'` and `bookings.selected_helper_id = <helperId>`.
- `HelperDispatchService.dispatchDirect()` creates a single offer targeted solely to `selected_helper_id`.
- Non-selected Helpers cannot accept (`JOB_OFFER_NOT_FOUND`).
- Rejection or timeout transitions the booking to `NO_HELPER` without automatic fanout or reassignment.

---

## Mobile Integration Handover

### 1. Why a Minimal Mobile Change Is Required

- `GET /api/v1/categories/{categoryId}/tasks?helperId={helperId}` requires **no Mobile change** — Mobile already sends `helperId` and now receives eligible fallback tasks automatically.
- `GET /api/v1/categories/{categoryId}/tasks/{taskId}/form-config` **must** continue returning `404 SERVICE_CONFIGURATION_NOT_FOUND` when called without `assignmentMode=DIRECT` because:
  1. Existing backend contract test `CustomerServiceConfigurationIntegrationTest.unpublishedAndDeactivatedAreUnavailable` asserts `404` on the default path.
  2. Normal (`AUTOMATIC`) bookings for unpublished tasks rely on `404` to use the standard `/bookings/estimate` + `/bookings` flow, whereas `BookingQuoteService` restricts fallback pricing exclusively to `INSTANT` + `DIRECT` bookings.

### 2. Updated Endpoints & Query Parameters

| Endpoint | Query Parameters | Behavior |
| --- | --- | --- |
| `GET /api/v1/customers/me/eligible-helpers` | `categoryId`, `taskId`, `latitude`, `longitude`, `page`, `size` | Returns `directBookingEligible: true` when published instant config OR valid fallback pricing exists. |
| `GET /api/v1/categories/{categoryId}/tasks` | `helperId` (optional) | When `helperId` is provided, returns active tasks in `categoryId` where `DirectBookingFallbackPricing.isDirectBookingAvailable(...)` is true. |
| `GET /api/v1/categories/{categoryId}/tasks/{taskId}/form-config` | `assignmentMode` (optional: `AUTOMATIC` or `DIRECT`) | Returns published config if active; if unpublished and `assignmentMode=DIRECT`, returns canonical `HOURLY` fallback config. Invalid `assignmentMode` returns `400 INVALID_ASSIGNMENT_MODE`. |
| `POST /api/v1/bookings/quote` | — | Accepts `assignmentMode: "DIRECT"`, `selectedHelperId`, `bookingMode: "INSTANT"`, `bookingDraft.schemaVersion: 1`, `durationHours`. |
| `POST /api/v1/bookings/confirm` | — | Confirms `quoteId` with `idempotencyKey`, pins `DIRECT` + `selectedHelperId`, and dispatches exclusively to that Helper. |

### 3. Configuration-Independent Fallback Response Contract

`GET /api/v1/categories/20001/tasks/30001/form-config?assignmentMode=DIRECT` (`200 OK`):

```json
{
  "schemaVersion": 1,
  "categoryId": 20001,
  "taskId": 30001,
  "pricingModel": "HOURLY",
  "supportsInstant": true,
  "supportsScheduled": false,
  "fields": [],
  "duration": {
    "minimum": 1,
    "maximum": 24,
    "step": 0.5,
    "defaultValue": 1,
    "unitLabel": "hours"
  }
}
```

Quote Request (`POST /api/v1/bookings/quote`):

```json
{
  "bookingDraft": {
    "categoryId": 20001,
    "taskId": 30001,
    "schemaVersion": 1,
    "durationHours": 2,
    "fieldValues": {}
  },
  "bookingMode": "INSTANT",
  "addressText": "Customer service address",
  "latitude": 20.265777,
  "longitude": 85.849579,
  "assignmentMode": "DIRECT",
  "selectedHelperId": 101
}
```

### 4. Exact Mobile Integration Changes Required (Mobile Team)

1. **`src/services/customerCatalogService.ts` (`getTaskFormConfig`)**:
   - Accept optional `assignmentMode?: 'DIRECT' | 'AUTOMATIC'` parameter and pass `{ params: { assignmentMode: 'DIRECT' } }` when `assignmentMode === 'DIRECT'`.
2. **`src/app/customer/booking.tsx`**:
   - Pass `assignmentMode === 'DIRECT' ? 'DIRECT' : undefined` to `customerCatalogService.getTaskFormConfig(categoryId, taskId, ...)` and include `assignmentMode` in the `useEffect` dependency array.
   - No UI layout changes, no client-side fallback pricing calculations, and no client-side `schemaVersion` fabrication required.

### 5. Error Handling Requirements

- `400 INVALID_ASSIGNMENT_MODE`: `assignmentMode` is not `AUTOMATIC` or `DIRECT`.
- `404 SERVICE_CONFIGURATION_NOT_FOUND`: Neither an active published configuration nor valid category-rate fallback pricing exists.
- `409 HELPER_NOT_ELIGIBLE` / `DIRECT_HELPER_INELIGIBLE` / `DIRECT_TASK_NOT_ELIGIBLE` / `HELPER_OFFLINE` / `HELPER_LOCATION_STALE` / `HELPER_OUT_OF_COVERAGE` / `HELPER_UNAVAILABLE` / `QUOTE_STALE`: Refresh discovery or quote and prompt the customer to reselect. Never fall back silently to `AUTOMATIC`.

### 6. End-to-End Direct Booking Workflow

1. Customer discovers eligible Helpers (`GET /api/v1/customers/me/eligible-helpers`) → selects Helper `A` (`directBookingEligible: true`).
2. Booking screen loads category config (`GET /categories/{c}/form-config`), Helper-eligible tasks (`GET /categories/{c}/tasks?helperId=A`), and task form config (`GET /categories/{c}/tasks/{t}/form-config?assignmentMode=DIRECT`).
3. Customer chooses duration and requests quote (`POST /api/v1/bookings/quote` with `assignmentMode: "DIRECT"`, `selectedHelperId: A`).
4. Customer confirms (`POST /api/v1/bookings/confirm`). Backend pins `assignment_mode='DIRECT'`, `selected_helper_id=A`, and dispatches exclusively to Helper `A`.
5. Only Helper `A` receives the offer in `GET /api/v1/helpers/me/job-requests`. Helper `A` accepts or rejects; rejection or timeout ends the booking in `NO_HELPER` without reassignment.

## Docker Integration Test Commands (Manual Execution)

Docker access is restricted in the current agent environment. Run the isolated integration suites manually from PowerShell:

```powershell
cd D:\Quess-Projects\Dosth-backend-team
.\scripts\test-helper-mobile.ps1 -TestFilter "CustomerEligibleHelpersIntegrationTest,CustomerServiceConfigurationIntegrationTest"
```
