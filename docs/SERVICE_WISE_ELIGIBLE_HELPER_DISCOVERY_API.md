# Service Wise Eligible Helper Discovery

## Endpoint

`GET /api/v1/customers/me/eligible-helpers`

The endpoint requires an authenticated active Customer. It lists available Helpers for one active category and task, ordered by server calculated distance. Discovery does not require a published Service Configuration; direct quotation supports either an active published instant-capable configuration or valid authoritative category-rate fallback pricing (`CATEGORY_RATE_FALLBACK`).

| Query parameter | Required | Meaning |
| --- | --- | --- |
| `categoryId` | yes | Active service category ID |
| `taskId` | yes | Active task belonging to `categoryId` |
| `latitude` | yes | Customer service location latitude, from -90 through 90 |
| `longitude` | yes | Customer service location longitude, from -180 through 180 |
| `page` | no | Zero based page; default `0`; returned positions are limited to the first 10,000 eligible results, including a partial final page |
| `size` | no | Page size from 1 through 100; default `20` |

Example:

```http
GET /api/v1/customers/me/eligible-helpers?categoryId=3&taskId=11&latitude=20.001&longitude=85.001&page=0&size=20
Authorization: Bearer <customer access token>
```

The response uses the existing `CustomerPageResponse` envelope. Each item contains `helperId`, `displayName`, `profilePictureUrl`, `profilePictureVersion`, `rating`, `reviewCount`, `approximateDistanceMeters`, `availableNow`, and `directBookingEligible`. `availableNow` reflects Helper presence, location, coverage and current availability. `directBookingEligible` is `true` when either (1) an active published configuration supports instant booking, or (2) no active published configuration exists and valid authoritative hourly fallback pricing (`category_rates` + `dynamic.booking.pricing-approved=true` + valid fee policy) is available. It is `false` when an active published configuration explicitly disallows instant booking or when no valid pricing source exists. Approximate distance is rounded to the nearest 100 metres. The Helper's exact GPS coordinates are never returned.

```json
{
  "content": [
    {
      "helperId": 42,
      "displayName": "Example Helper",
      "profilePictureUrl": "/api/v1/public/helpers/42/profile-picture?v=0123456789abcdef",
      "profilePictureVersion": "0123456789abcdef",
      "rating": 4.8,
      "reviewCount": 12,
      "approximateDistanceMeters": 300,
      "availableNow": true,
      "directBookingEligible": true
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

Empty results are successful and keep the same pagination envelope:

```json
{
  "content": [],
  "page": 0,
  "size": 20,
  "totalElements": 0,
  "totalPages": 0,
  "first": true,
  "last": true
}
```

## Eligibility rules

The task and category must be active. A Helper must have an active Helper account, approved profile, approved KYC application, and exactly four current approved KYC documents that remain usable in configured storage. Discovery does not require a previous booking between the Customer and Helper or a published Service Configuration.

Redis presence must have an unexpired online lease (`helper.mobile.presence-ttl`, default `120s`). GPS must be present, valid, no more than `helper.mobile.location-future-skew` (default `60s`) ahead of the server clock, and within `helper.mobile.location-max-age` (default `120s`) using `min(capturedAt, now)` so future timestamps never extend freshness. PostGIS compares the live Helper coordinates to the requested service location using the configured `helper.workflows.radius-meters`. The Helper must have no active booking or unreleased reservation that conflicts with availability now. Results are distance ranked with Helper ID as the stable tie breaker.

The endpoint reads candidates in keyset batches of 250, checks KYC in a database batch, reads Redis presence through a pipeline, and evaluates coverage and booking conflicts through a bounded PostGIS/database query. It does not call a third party maps API. Discovery is an availability snapshot; the quote, confirmation and offer acceptance paths revalidate eligibility and do not fall back to another Helper if the selected Helper becomes unavailable. The live Redis coordinates are checked with the same PostGIS geography distance rules as nearby matching. Discovery uses the live coordinate batch as its PostGIS input because the stored helper-location GiST index represents a throttled snapshot and cannot safely prune Helpers who moved since that snapshot. No schema or index migration is needed.

Quote creation uses an active published Service Configuration when one exists. When no active published configuration exists for an `INSTANT` + `DIRECT` booking, it uses authoritative hourly fallback pricing derived from the active `category_rates` row and `payment.fee.*` policy (`pricing_source = 'CATEGORY_RATE_FALLBACK'`, `configuration_id = NULL`, `revision_id = NULL`, `schemaVersion = 1`). An active published configuration that disallows instant booking is never overridden by fallback pricing. If an Admin publishes a configuration after a fallback quote is created, refreshing or confirming that quote returns `QUOTE_STALE`. Confirmation reads and revalidates the quoted source and financial snapshot before pinning the direct Helper. Discovery may return an available Helper with `directBookingEligible: false` when no valid pricing source exists or an active published configuration disables instant booking; clients must keep direct booking disabled until the flag is true.

`totalElements` counts every eligible Helper, including matches beyond the 10,000-result window. `totalPages` and `last` describe the pages that can be retrieved within that window. Clients cannot page beyond 10,000 results; changing the service location may change which Helpers rank inside the window.

## Direct booking handoff

Use the returned `helperId` with the existing instant quote endpoint. Submit `assignmentMode: "DIRECT"` and `selectedHelperId` alongside the normal booking draft; the task draft and coordinates must match the discovery request. `bookingDraft` remains service configuration driven, and its `schemaVersion` and fields come from the existing customer catalog APIs.

```json
{
  "bookingDraft": {
    "categoryId": 3,
    "taskId": 11,
    "schemaVersion": 1,
    "durationHours": 2,
    "fieldValues": {}
  },
  "bookingMode": "INSTANT",
  "addressText": "Customer selected service address",
  "latitude": 20.001,
  "longitude": 85.001,
  "assignmentMode": "DIRECT",
  "selectedHelperId": 42
}
```

Call `POST /api/v1/bookings/quote`, retain the returned quote ID and selected Helper, and use `GET /api/v1/bookings/quotes/{id}` to refresh quote state when needed. Then call `POST /api/v1/bookings/confirm` with that quote ID and an idempotency key. The quote response exposes `assignmentMode` and `selectedHelperId`. The confirmation response keeps `bookingId`, `status`, `quoteId`, and `createdAt`, and now also exposes `assignmentMode` and `selectedHelperId` for client state recovery. The added response properties are backward compatible.

The server pins the booking to that Helper and dispatches the targeted offer. The dispatch worker, acceptance, timeout and recovery paths preserve exclusivity. Rejection or timeout does not fan out or reassign the booking. A new booking, including an automatic booking, requires a separate customer action. Scheduled direct booking remains unsupported.

## Mobile integration sequence

1. On every service details page, call this API with the current category, task and service address coordinates. Do not special case service names or categories in the Mobile app.
2. Render only Helpers in `content`; keep the selected `helperId` with the current task and address state.
3. If the customer changes task, category or address, clear the selection and reload eligible Helpers. The previous result is no longer authoritative.
4. If `directBookingEligible` is true, request an instant quote with `assignmentMode: "DIRECT"` and `selectedHelperId`. Store the quote ID and selected Helper ID together.
5. Confirm that quote with the existing idempotency key. Restore the selection from the quote or confirmation response after a lost response or app restart.
6. If the quote or confirmation returns an eligibility conflict such as `DIRECT_HELPER_INELIGIBLE`, `DIRECT_TASK_NOT_ELIGIBLE`, `HELPER_OFFLINE`, `HELPER_LOCATION_STALE`, `HELPER_OUT_OF_COVERAGE`, `HELPER_UNAVAILABLE`, or `QUOTE_STALE`, refresh discovery or the quote and ask the customer to choose again. Do not retry as automatic booking.
7. If the selected Helper rejects or times out, show the terminal direct booking state. Offer a new booking path only after explicit customer action.

## Errors

| HTTP | Code | Cause |
| --- | --- | --- |
| 400 | `INVALID_CATEGORY`, `INVALID_TASK_SELECTION`, `INVALID_SERVICE_LOCATION`, `INVALID_PAGE`, `INVALID_SIZE` | Invalid input or task/category pairing |
| 403 | `CUSTOMER_REQUIRED`, `ACTIVE_CUSTOMER_REQUIRED` | Customer role or active account requirement failed |
| 404 | `CATEGORY_NOT_FOUND` | Requested category is unavailable |
| 503 | `QUOTE_POLICY_UNAPPROVED`, `CONFIRMATION_POLICY_UNAPPROVED`, `DIRECT_DISPATCH_UNAVAILABLE`, `HELPER_PRESENCE_UNAVAILABLE` | Direct booking policy is disabled or a required availability dependency is unavailable |

An empty `content` list means no Helper currently satisfies all rules for the requested service and location. It does not disclose private KYC, account, booking, or presence failure details.
