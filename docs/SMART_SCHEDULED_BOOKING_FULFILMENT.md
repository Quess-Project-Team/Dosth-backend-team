# Smart Scheduled Booking & Fulfilment Engine

SSFE is disabled by default. Scheduled bookings continue through the existing backend while the feature is off.

## Activation

Enable SSFE only after confirming all of these settings in the deployment environment:

```properties
scheduled-fulfilment.enabled=true
scheduled-fulfilment.policy-approved=true
helper.workflows.enabled=true
helper.workflows.policy-approved=true
helper.workflows.automatic-dispatch=true
helper.messaging.enabled=true
```

Flyway migrations V30 through V34 must be applied. Startup fails closed if the workflow, durable messaging, policy approval, or schema prerequisites are missing. The tracked `application.yml`, `.env.example`, and `compose.yaml` templates keep SSFE disabled by default.

The configurable defaults are 60 minutes minimum advance time, a seven day horizon, 20% capacity buffer, ten minute capacity hold and offer expiry, 15 minute advance discovery, 60 second catch-up and replacement discovery, 60 minute reminder, 15 minute reconfirmation response window, and readiness verification 30 minutes before service. The initial ranking weights are availability confidence 40%, verified customer ratings 30%, and acceptance reliability 30%.

## Scheduled capacity and confidence

For pools with two or more eligible helpers, reservable capacity keeps the existing whole-helper calculation: `floor(eligible helpers × (1 − capacity buffer))`. When exactly one helper is eligible and the configured buffer is below 100%, capacity admits one reservable unit; a 100% buffer still admits none. A one-helper estimate remains `LOW` confidence.

The one-helper exception only allows a booking demand to enter the normal guarded commitment flow. It does not provide a backup: if the sole eligible helper later becomes unavailable, a replacement helper may not be available. Eligibility checks, transactional capacity holds, durable helper reservations, and overlap protection continue to apply.

## Customer progress

`GET /api/v1/bookings/{id}/scheduled-fulfilment` returns durable SSFE state for an owned scheduled booking:

```json
{
  "status": "HELPER_RECONFIRMED",
  "assignment_generation": 2,
  "scheduled_at": "2027-01-10T12:00:00Z",
  "reconfirmation_status": "CONFIRMED",
  "reconfirmed_at": "2027-01-10T11:16:00Z",
  "readiness_status": "PENDING",
  "readiness_checked_at": null
}
```

Progress status values include `ADVANCE_ASSIGNMENT_PENDING`, `HELPER_COMMITTED`, `HELPER_RECONFIRMED`, `REPLACEMENT_IN_PROGRESS`, `EN_ROUTE`, `UNABLE_TO_FULFIL`, `SERVICE_STARTED`, `COMPLETED`, and `CANCELLED`.

## Helper scheduled work

- `GET /api/v1/helpers/me/job-requests` includes scheduled advance offers with `booking_type`, `scheduled_at`, and `future_commitment_required`.
- `POST /api/v1/bookings/{id}/accept` accepts an offer and durably reserves the helper’s future interval.
- `POST /api/v1/bookings/{id}/reconfirmation` accepts `{"available":true,"expected_generation":2}` or reports the assignment unavailable.
- `GET /api/v1/helpers/me/upcoming-scheduled-bookings` returns paged, currently assigned future bookings with their generation-scoped fulfilment state.

## Helper preferences

`GET /api/v1/helpers/me/service-areas` reads the helper’s future service areas. `PUT` replaces the list, for example:

```json
{
  "areas": [
    {
      "latitude": 20.0,
      "longitude": 85.0,
      "radius_meters": 5000,
      "valid_from": "2026-12-28T00:00:00Z",
      "valid_until": null,
      "active": true
    }
  ]
}
```

The API accepts up to 100 areas, latitude from -90 to 90, longitude from -180 to 180, and radius from 250 to 100000 metres. An update that would remove coverage for an accepted future assignment returns `409 SERVICE_AREA_CONFLICT` and retains the previous areas.

Optional availability windows remain on `GET` and `PUT /api/v1/helpers/me/availability-windows`. Before a helper configures windows, absence of windows is unrestricted. Once configured, future assignments must fit a declared window. An empty configured list means unavailable for future scheduled work.

## Lifecycle and delivery

Advance discovery uses declared service areas and availability. Current GPS is optional until the final live readiness check; current GPS and available route estimates are used there and for emergency replacement. If route data is unavailable, readiness records `PROXIMITY_ONLY` without inventing an ETA. Scheduled service start is rejected before `scheduled_at`.

The existing outbox durably records scheduled reminders, reconfirmation requests, readiness checks, assignment changes, and replacement work. This API does not assert that a push provider accepted or delivered a notification.
