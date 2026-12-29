# Direct Scheduled Booking API Contract

> **Scope:** Customer-selected **DIRECT + SCHEDULED** booking on top of the Smart Scheduled Booking & Fulfilment Engine (SSFE).
> Customers pick a specific eligible Helper during discovery and reserve that Helper for a future `scheduledAt`. Unlike `AUTOMATIC + SCHEDULED`, there is **no pooled fallback** and **no pooled capacity admission** — if the selected Helper declines, times out, cancels, fails reconfirmation/readiness, or loses eligibility, the booking transitions to `NO_HELPER` (`booking.no_helper`).

---

## 1. Configuration & Fail-Closed Gating

All flags are fail-closed (`false` by default). Enabling Direct Scheduled Booking requires ALL of:

| Component | Property | Purpose | Missing/False Error |
|---|---|---|---|
| Dynamic quoting | `dynamic.booking.quote-policy-approved=true` | Enables `/api/v1/bookings/quote` and `/quotes/{id}` | `503 QUOTE_POLICY_UNAPPROVED` |
| Scheduling policy | `dynamic.booking.scheduling-policy-approved=true` | Enables `bookingMode=SCHEDULED` in dynamic quoting and config metadata | `503 QUOTE_POLICY_UNAPPROVED` |
| Dynamic fallback pricing | `dynamic.booking.pricing-approved=true` | Enables `CATEGORY_RATE_FALLBACK` when no published `service_configurations` row exists | `503 DYNAMIC_PRICING_POLICY_UNAPPROVED` |
| Dynamic confirmation | `dynamic.booking.confirmation-policy-approved=true` | Enables `/api/v1/bookings/confirm` | `503 CONFIRMATION_POLICY_UNAPPROVED` |
| Helper workflow | `helper.workflows.enabled=true` & `helper.workflows.policy-approved=true` | Enables direct eligibility, dispatch, offer accept/reject | `503 DIRECT_DISPATCH_UNAVAILABLE` |
| SSFE engine | `scheduled-fulfilment.enabled=true` & `scheduled-fulfilment.policy-approved=true` | Enables SSFE time window, service areas, reservations, reconfirmation, readiness | `503 SCHEDULED_FULFILMENT_NOT_ENABLED` |

### Relevant Timing & Protection Properties (`scheduled-fulfilment.*`)
- `scheduled-fulfilment.minimum-advance-time` (default `PT1H`)
- `scheduled-fulfilment.scheduling-horizon` (default `P7D`)
- `scheduled-fulfilment.offer-expiration` (default `PT10M`, capped at `scheduledAt`)
- `scheduled-fulfilment.reconfirmation-lead-time` / `readiness-lead-time` / replacement deadlines: reused from SSFE (`ScheduledFulfilmentProperties`)
- Pre-service buffer seam: `DirectBookingEligibility.isAvailableForScheduledInterval` delegates directly to `HelperSchedulingService.available(...)` / `reserve(...)` so any SSFE buffer (such as `pre-service-buffer`) applies automatically without parallel math.

---

## 2. Database Migration

- **V35 (`V35__allow_direct_scheduled_fallback_quotes.sql`):**
  Updates `dynamic_booking_quotes` check constraint `chk_dynamic_booking_quotes_fallback_mode` so fallback (`pricing_source = 'CATEGORY_RATE_FALLBACK'`) supports `HOURLY` for both `booking_mode = 'INSTANT'` and `booking_mode = 'SCHEDULED'` across both `AUTOMATIC` and `DIRECT` quotes.

---

## 3. Endpoints

### 3.1 Form Config Metadata
`GET /api/v1/categories/{category}/tasks/{task}/form-config?assignmentMode=DIRECT`

- Auth: Customer / Public read (matches existing `form-config`).
- Behaviour:
  - Published `service_configurations` takes precedence (`supportsInstant`, `supportsScheduled` reflect `service_configuration_revisions`).
  - When unpublished and `assignmentMode=DIRECT`, uses `DirectBookingFallbackPricing` (`CATEGORY_RATE_FALLBACK`, `schemaVersion=1`, `pricingModel=HOURLY`).
    - `supportsInstant`: `true` if instant fallback pricing is valid.
    - `supportsScheduled`: `true` iff SSFE + scheduling policy are enabled/approved AND scheduled fallback pricing is valid.
  - When `supportsScheduled == true` and `scheduled-fulfilment.enabled=true`, appends additive `"scheduling"` object:
    ```json
    "scheduling": {
      "minimum_advance_seconds": 3600,
      "horizon_seconds": 604800
    }
    ```

### 3.2 Eligible Helpers Discovery (Scheduled Direct)
`GET /api/v1/customers/me/eligible-helpers`

- Role: `CUSTOMER` (`ROLE_CUSTOMER`).
- Query parameters:
  - Required: `categoryId`, `taskId`, `latitude`, `longitude`, optional `page` (default `0`), `size` (default `20`).
  - Scheduled Direct (optional, additive): `bookingMode=SCHEDULED`, `scheduledAt=<ISO-8601 UTC>`, optional `durationHours=<BigDecimal>`.
- Behaviour when `bookingMode=SCHEDULED` (or `scheduledAt`/`durationHours` supplied):
  - Rejects `bookingMode` other than `INSTANT` / `SCHEDULED` (`400 INVALID_BOOKING_MODE`).
  - Rejects `bookingMode=INSTANT` with `scheduledAt` (`400 INVALID_VALUE`).
  - Validates `scheduledAt` against `ScheduledBookingTimePolicy` (`400 SCHEDULED_TIME_REQUIRED` / `400 SCHEDULED_TIME_TOO_SOON` / `400 SCHEDULED_TIME_TOO_FAR`).
  - Fails closed if `helper.workflows` or `scheduled-fulfilment` not enabled/approved (`503 DIRECT_DISPATCH_UNAVAILABLE` / `503 SCHEDULED_FULFILMENT_NOT_ENABLED`).
  - Requires `durationHours >= 0.5 && <= 24 && % 0.5 == 0` when provided (`400 INVALID_VALUE`); defaults from active rate `minimum_hours` (else `1.0`).
  - Does **not** require live GPS freshness (`locationMaxAge`) or live online presence (`presence.read`) for inclusion!
  - Filters strictly by:
    1. Active user (`role='HELPER'`, `status='ACTIVE'`), `approval_status='APPROVED'`, `helper_eligibility` (`APPROVED` KYC).
    2. Category & task active (`directEligibility` task/category alignment, respecting published `supports_scheduled` vs fallback).
    3. Active `helper_service_areas` valid at `scheduledAt` covering `(latitude, longitude)` via `ST_DWithin`.
    4. Shared `HelperSchedulingService.available(helperId, syntheticBooking, now)` check (conflicts against reservations, availability windows, and any future pre-service buffer).
  - Ranks deterministically by nearest declared service-area center rounded to 100m buckets (`approximateDistanceMeters`), rating desc, reviewCount desc, helperId asc.
  - Populates `availableNow` strictly as a non-blocking informational flag from live Redis presence/freshness for page slice items; sets `directBookingEligible` from published `supportsScheduled` or fallback availability.

### 3.3 Dynamic Quote Creation & Revalidation
`POST /api/v1/bookings/quote` and `GET /api/v1/bookings/quotes/{id}`

- Request body (`BookingQuoteService.Request`):
  - `bookingMode`: `"SCHEDULED"`
  - `assignmentMode`: `"DIRECT"`
  - `selectedHelperId`: positive `Long` helper ID (required; `400 INVALID_SELECTED_HELPER` otherwise)
  - `scheduledAt`: ISO-8601 instant (validated via `ScheduledBookingTimePolicy`)
  - `bookingDraft`, `addressText`, `latitude`, `longitude`, optional `offerId`
- Behaviour:
  - Fails closed (`503`) if quoting, scheduling, pricing (for fallback), direct workflow, or SSFE is disabled/unapproved.
  - Published `service_configurations` must have `supports_scheduled = true`; otherwise `CATEGORY_RATE_FALLBACK` is synthesized for `HOURLY`.
  - Runs `DirectBookingEligibility.requireScheduledEligible(...)` on both `create` and `read`:
    - Helper account + KYC (`409 DIRECT_HELPER_INELIGIBLE`)
    - Task scheduled authorization / fallback exclusivity (`409 DIRECT_TASK_NOT_ELIGIBLE`)
    - Future time & valid duration (`409 SCHEDULED_TIME_TOO_SOON` / `409 DIRECT_DURATION_UNAVAILABLE`)
    - Service area coverage at `scheduledAt` (`409 HELPER_OUT_OF_COVERAGE`)
    - `HelperSchedulingService.available` seam (`409 HELPER_UNAVAILABLE`)

### 3.4 Booking Confirmation
`POST /api/v1/bookings/confirm`

- Lock order in PostgreSQL:
  `users`/`helper_profiles` (`FOR SHARE`) FIRST -> `categories`/`tasks` (`FOR SHARE`) -> `service_configurations` (`FOR SHARE`) -> `dynamic_booking_quotes` (`FOR UPDATE`) -> `bookings`.
- Skips pooled `ScheduledCapacityAdmissionService.admit(...)` on confirm for `DIRECT + SCHEDULED`.
- Creates booking in `SEARCHING` with `booking_type = 'SCHEDULED'`, `scheduled_at`, pins `assignment_mode = 'DIRECT'`, `selected_helper_id = <id>` BEFORE invoking `CustomerBookingService.requestDirectDispatch(bookingId)` (`dispatch.work` outbox event).
- Returns idempotent `BookingConfirmationService.Result`:
  `{ bookingId, status, quoteId, createdAt, assignmentMode: "DIRECT", selectedHelperId }`.

### 3.5 Helper Exclusive Offer & Acceptance
- `HelperDispatchService.dispatch(bookingId)`:
  - Checks `isDirect(bookingId)` before SSFE `ScheduledAdvanceDiscoveryService.discover(bookingId)`.
  - `dispatchDirect` creates a single `OPEN` `helper_dispatch_attempts` row and one exclusive `PENDING` `helper_job_offers` row for `selected_helper_id`, scoped to `assignment_generation`.
  - Offer `expires_at = min(now + scheduled-fulfilment.offer-expiration, scheduledAt)`. If `expires <= now`, transitions directly to `NO_HELPER`.
  - Emits `dispatch.request` (to `selected_helper_id`) and `dispatch.timeout` (scheduled at `expires_at`), both carrying `assignment_generation`.
- `GET /api/v1/helpers/me/job-requests`:
  - Returns `Offer` items including `"assignment_mode": "DIRECT"` (snake_case), `"future_commitment_required": true`, `"booking_type": "SCHEDULED"`, `"scheduled_at"`, `"expires_in_seconds"`.
- `POST /api/v1/bookings/{id}/accept`:
  - Only `selected_helper_id` may accept (`404 JOB_OFFER_NOT_FOUND` for other helpers).
  - Validates `requireDirectScheduledBookingEnabled`, account/KYC, task/category eligibility, area coverage at `scheduledAt`, and `HelperSchedulingService.available`. Does **not** require live GPS (`presence`) on advance acceptance.
  - Inserts GiST reservation via `HelperSchedulingService.reserve`, updates `bookings` (`helper_id`, `status = 'ASSIGNED'`), writes `'CONVERTED'` row into `scheduled_capacity_holds`, inserts `scheduled_fulfilment_assignments` via `ScheduledFulfilmentLifecycleService.assigned`, emits `booking.assigned` and `booking.scheduled_helper_committed`.

---

## 4. Failure & Cancellation Policy (`NO_HELPER`, Zero Pooled Fallback)

For `DIRECT + SCHEDULED`, if any post-confirm or post-accept failure occurs:
1. Helper rejects offer (`POST /api/v1/bookings/{id}/reject` -> `dispatch.timeout`) -> `SEARCHING` -> `NO_HELPER` + `booking.no_helper`.
2. Offer expires without acceptance (`dispatch.timeout`) -> `SEARCHING` -> `NO_HELPER` + `booking.no_helper`.
3. Helper fails at dispatch re-check (`dispatchDirect` pre-offer check) -> `SEARCHING` -> `NO_HELPER` + `booking.no_helper`.
4. Helper cancels after acceptance, misses reconfirmation, responds `UNAVAILABLE`, fails readiness check, or becomes KYC/area/availability ineligible (`ScheduledReplacementService.replaceCurrent` / `BookingAssignmentLifecycle.reassign`):
   - Releases `helper_booking_reservations`, marks `scheduled_capacity_holds` `RELEASED`, closes `scheduled_fulfilment_assignments`, closes `booking_assignment_history` as `CANCELLED`.
   - Transitions `bookings.status` to `NO_HELPER`, increments `assignment_generation`, clears `helper_id`/`assigned_at`.
   - Writes `booking_events` (`booking.no_helper`) and emits `booking.no_helper` notification to customer.
   - **Never** sets status back to `SEARCHING` and **never** emits `dispatch.work` to other helpers.

---

## 5. Lifecycle Timeline

1. **T0 (Discovery):** `GET /api/v1/categories/{cat}/tasks/{task}/form-config?assignmentMode=DIRECT` & `GET /api/v1/customers/me/eligible-helpers?bookingMode=SCHEDULED&scheduledAt=...`
2. **T1 (Quote):** `POST /api/v1/bookings/quote` (`bookingMode=SCHEDULED`, `assignmentMode=DIRECT`, `selectedHelperId=...`)
3. **T2 (Confirm):** `POST /api/v1/bookings/confirm` -> Booking created (`SEARCHING`, `DIRECT`, `selected_helper_id` set, no pooled hold), `dispatch.work` emitted.
4. **T3 (Exclusive Offer):** `HelperDispatchService.dispatchDirect` creates 10-min offer (`<= scheduledAt`) for `selected_helper_id`; emits `dispatch.request` & `dispatch.timeout`.
5. **T4 (Accept):** `POST /api/v1/bookings/{id}/accept` -> Reservation locked, `scheduled_capacity_holds` = `CONVERTED`, `scheduled_fulfilment_assignments` created, status = `ASSIGNED`.
6. **T5..T6 (Reconfirmation / Readiness / Execution):** Managed identically by existing SSFE (`ScheduledReconfirmationService`, `ScheduledReadinessService`), with any failure closing directly to `NO_HELPER` via `ScheduledReplacementService.replaceCurrent`.

---

## 6. Mobile App Integration Summary

1. Check `supportsScheduled` (and optional `scheduling.minimum_advance_seconds` / `horizon_seconds`) from `GET /api/v1/categories/{c}/tasks/{t}/form-config?assignmentMode=DIRECT`.
2. When user picks "Pick a Helper" + future date/time, call `GET /api/v1/customers/me/eligible-helpers?categoryId=...&taskId=...&latitude=...&longitude=...&bookingMode=SCHEDULED&scheduledAt=...&durationHours=...`.
   - Helpers can be eligible for future booking even when `availableNow == false`.
3. Pass `bookingMode: "SCHEDULED"`, `assignmentMode: "DIRECT"`, `selectedHelperId`, and `scheduledAt` to `POST /api/v1/bookings/quote`, then `POST /api/v1/bookings/confirm`.
4. Listen for push/WebSocket booking status updates (`ASSIGNED`, `booking.scheduled_helper_committed`, or `NO_HELPER` / `booking.no_helper` if the selected Helper declines or is unavailable — prompt user to pick another Helper rather than expecting auto-reassignment).
5. On the Helper app, `GET /api/v1/helpers/me/job-requests` exposes `assignment_mode: "DIRECT"` and `booking_type: "SCHEDULED"` with `future_commitment_required: true`.
