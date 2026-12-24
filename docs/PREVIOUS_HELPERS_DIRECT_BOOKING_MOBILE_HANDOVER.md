# Previous Helpers and Direct Booking Mobile Handover

Audience: Laxmikant Naik. Backend contract aligned with Mobile PR #54 (`03165bfa3e30e17df149f94c536335047597c74f`).

## Mobile PR #54 source audit

PR #54 is merged. Its Previous Helpers screen currently renders the heading, three filter buttons, and an empty state. The filter buttons only change local state. It does not call an API, define a previous-helper response type, render helper cards, or implement Book Again. There is no previous-helper mock row data in the PR to replace.

The existing public-helper type in `src/types/customer.ts` uses `photoObjectKey`; the backend profile-picture contract is `profilePictureUrl` plus `profilePictureVersion`. Use the URL returned by the backend and the version only for cache invalidation. Do not construct a URL from an object key.

### Mobile file mapping

| Mobile file | Integration work for Laxmikant |
| --- | --- |
| `src/app/customer/(tabs)/index.tsx` | Keep the existing Browse Helpers/Rebook a Helper navigation to `/customer/previous-helpers`. No helper parameters are passed from the home screen. |
| `src/app/customer/_layout.tsx` | Keep the registered Previous Helpers route. |
| `src/app/customer/previous-helpers.tsx` | Replace local-only filter state and the unconditional empty state with loading, retry, empty, list, pagination, availability, and Book Again states. Fetch on screen focus and refresh. |
| `src/styles/customer/previousHelpers.styles.ts` | Reuse and tune the existing card and Book Again styles when rendering real response rows. |
| `src/app/customer/cleaning-helpers.tsx` | Keep the existing discovery flow. It can supply the same profile picture contract after the type update. |
| `src/styles/customer/customerCleaningHelpers.styles.ts` | No direct API changes; retain the merged PR #54 screen styling. |
| `src/components/customer/home/BrowseHelpersCard.tsx` | Keep the existing CTA copy and route behavior. |
| `src/types/customer.ts` | Add `PreviousHelper` types. Replace `photoObjectKey` use in public helper presentation with `profilePictureUrl` and `profilePictureVersion`. |
| `src/services/customerCatalogService.ts` | Add `getPreviousHelpers(filter, page, size)` and `getTasks(categoryId, helperId)` calls. Preserve existing generic category/task calls. |
| `src/types/dynamicPricing.ts` | Add optional `assignmentMode` and `selectedHelperId` to the quote request, and add those fields to the quote response. |
| `src/app/customer/booking.tsx` | Read the Book Again route parameters, preserve the helper selection through review, and send an instant DIRECT quote. Disable scheduled mode while a selected helper is active. |
| `src/services/customerBookingService.ts` | Reuse the existing `/bookings/quote`, `/bookings/quotes/{id}`, and `/bookings/confirm` calls with the updated types. |
| `src/utils/dynamicQuoteSnapshot.ts` | Include `assignmentMode` and `selectedHelperId` in request snapshots so quote edits or retries cannot silently lose the chosen helper. |
| `src/utils/dynamicBookingConfirmation.ts` | Keep confirmation keyed by `quoteId` and `idempotencyKey`; no helper ID is accepted at confirmation time. |
| `src/app/customer/finding-helper.tsx` | Keep the existing booking status polling/navigation and show a terminal no-helper state for a direct request. Do not silently retry with automatic assignment. |

## API inventory

All JSON property names below use the backend's camelCase record serialization.

### 1. Previous Helpers

`GET /api/v1/customers/me/recent-helpers?filter=RECENT&page=0&size=20`

- Authentication: `Authorization: Bearer <customer JWT>` with `ROLE_CUSTOMER`; customer account must be active.
- Query: `filter` is `RECENT`, `TOP_RATED`, or `AVAILABLE_NOW`; `page` is zero-based; `size` is 1–100 (default 20).
- Loading: show a list loading state; reset to page 0 when the filter changes.
- Empty: `content: []`; show the empty state only when `totalElements` is 0.
- Offline/unavailable: `online`, `gpsFresh`, and `bookingEligible` are live observations. If Redis cannot be read, the endpoint returns 503 `HELPER_PRESENCE_UNAVAILABLE`; show a retry or unavailable state and do not label cached helpers as available.

Response shape:

```json
{
  "content": [
    {
      "id": 91,
      "fullName": "Asha Kumar",
      "profilePictureUrl": "/api/v1/public/helpers/91/profile-picture?v=0123456789abcdef",
      "profilePictureVersion": "0123456789abcdef",
      "ratingAverage": 4.8,
      "ratingCount": 27,
      "online": true,
      "gpsFresh": true,
      "bookingEligible": true,
      "eligibilityReasons": [],
      "eligibleCategories": [
        {
          "categoryId": 4,
          "categoryName": "Home Cleaning",
          "tasks": [
            { "taskId": 12, "taskName": "Deep cleaning", "configurationId": 8, "schemaVersion": 1 }
          ]
        }
      ],
      "lastBookingAt": "2026-12-20T11:30:00Z",
      "lastCompletedService": {
        "categoryId": 4,
        "categoryName": "Home Cleaning",
        "taskIds": [12],
        "taskNames": ["Deep cleaning"]
      },
      "completedBookingCount": 3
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

`bookingEligible` means the helper currently passes account/KYC eligibility, is online with fresh GPS (`helper.mobile.location-future-skew` default `60s` ahead of server clock, `helper.mobile.location-max-age` default `120s` max age with future timestamps capped at server `now`), and has at least one current published instant task or eligible category-rate fallback task in a helper-selected category. It cannot guarantee availability at an address; coverage and booking conflicts are checked by `/helpers/{helperId}/rebook-eligibility`, at quote time, and at dispatch time. Category membership is not represented as a KYC-approved skill. Existing task-specific qualification or safety restrictions must continue to be enforced.

Filter mapping:

| Chip | `filter` | Result order |
| --- | --- | --- |
| Recent | `RECENT` | Most recent successfully completed service first |
| Top Rated | `TOP_RATED` | Rating average, review count, then recency |
| Available Now | `AVAILABLE_NOW` | Currently booking-eligible previous helpers, then recency |

### 1b. Targeted Rebook Eligibility Check

`GET /api/v1/customers/me/helpers/{helperId}/rebook-eligibility?latitude=12.9716&longitude=77.5946`

- Authentication: `Authorization: Bearer <customer JWT>` with `ROLE_CUSTOMER`; active customer account required (`403 ACTIVE_CUSTOMER_REQUIRED` otherwise).
- Read-only & caching: executes in `@Transactional(readOnly = true)` with zero row locks and returns `Cache-Control: no-store`.
- Query parameters: required `latitude` (`-90..90`) and `longitude` (`-180..180`), validated to return `400 VALIDATION_ERROR` with `fieldErrors`.
- History ownership: the customer must have at least one `COMPLETED` or `PAID` booking with a finished `job_sessions` row for `{helperId}`; otherwise returns `404 REBOOK_HELPER_NOT_FOUND` without exposing other customers' history or whether the helper exists.
- Feature & policy gates: returns the same `503` codes as `/eligible-helpers` when disabled (`QUOTE_POLICY_UNAPPROVED`, `CONFIRMATION_POLICY_UNAPPROVED`, `DIRECT_DISPATCH_UNAVAILABLE`), or `503 HELPER_PRESENCE_UNAVAILABLE` if Redis cannot be read.
- Evaluation & reason codes: collects all applicable reasons in order (`HELPER_NOT_FOUND`, `WRONG_ROLE`, `ACCOUNT_INACTIVE`, `HELPER_NOT_APPROVED`, `KYC_NOT_APPROVED`, `DOCUMENTS_NOT_APPROVED_OR_UNAVAILABLE`, `OFFLINE`, `LOCATION_STALE`, `OUT_OF_COVERAGE`, `BUSY`, `NO_ELIGIBLE_TASKS`). Location freshness allows up to `60s` clock skew (`helper.mobile.location-future-skew`) and `120s` max age (`helper.mobile.location-max-age`) with future capture times clamped to server `now`.
- `offeredCategories`: uses the exact same offered category/task resolution as `/recent-helpers` (`{ categoryId, categoryName, tasks: [{ taskId, taskName }] }`).

```json
{
  "helper": {
    "id": 91,
    "fullName": "Asha Kumar",
    "profilePictureUrl": "/api/v1/public/helpers/91/profile-picture?v=0123456789abcdef",
    "profilePictureVersion": "0123456789abcdef",
    "ratingAverage": 4.8,
    "ratingCount": 27
  },
  "eligible": false,
  "reasons": ["OUT_OF_COVERAGE", "BUSY"],
  "offeredCategories": [
    {
      "categoryId": 4,
      "categoryName": "Home Cleaning",
      "tasks": [
        { "taskId": 12, "taskName": "Deep cleaning" }
      ]
    }
  ],
  "lastCompletedService": {
    "categoryId": 4,
    "categoryName": "Home Cleaning",
    "taskIds": [12],
    "taskNames": ["Deep cleaning"]
  }
}
```

### 2. Helper-scoped task catalog

`GET /api/v1/categories/{categoryId}/tasks?helperId=91`

- Authentication: the existing catalog GET routes are public; no bearer token is required by this route.
- Query: optional `helperId`. Omitting it preserves the existing general catalog response. Supplying it returns only active, published, instant-supported tasks in the helper's current category association and requires current account/KYC eligibility.
- Response: array of existing `TaskItemResponse` values: `id`, `categoryId`, `name`, `description`, `active`, `imageUrl`, `displayOrder`.
- Empty: `[]` means the helper has no currently eligible instant task in that category; ask the customer to choose another eligible service.
- Errors: `INVALID_CATEGORY`, `INVALID_HELPER`, `CATEGORY_NOT_FOUND`, or `HELPER_NOT_ELIGIBLE`.

Example:

```json
[
  { "id": 12, "categoryId": 4, "name": "Deep cleaning", "description": null,
    "active": true, "imageUrl": null, "displayOrder": 1 }
]
```

### 3. Create a quote

`POST /api/v1/bookings/quote`

- Authentication: customer bearer JWT with `ROLE_CUSTOMER`; active customer account required.
- Request: existing dynamic quote fields plus `assignmentMode` and `selectedHelperId` for direct booking. Omit both or send `assignmentMode: "AUTOMATIC"` for existing behavior. `selectedHelperId` is allowed only for `DIRECT`.
- Direct is instant only. A `DIRECT` + `SCHEDULED` request returns `400 DIRECT_SCHEDULED_UNSUPPORTED`.
- The server validates the current helper KYC/account status, category association, active published instant task configuration, online presence, fresh GPS, configured coverage radius, and current booking/reservation conflicts. It makes no Google Maps request.

Request example:

```json
{
  "bookingDraft": {
    "categoryId": 4,
    "taskId": 12,
    "schemaVersion": 1,
    "durationHours": 2,
    "fieldValues": {}
  },
  "bookingMode": "INSTANT",
  "addressText": "12 Example Road, Bengaluru",
  "latitude": 12.9716,
  "longitude": 77.5946,
  "assignmentMode": "DIRECT",
  "selectedHelperId": 91
}
```

Response example:

```json
{
  "quoteId": "39f75594-8c98-4f0c-b88e-6ef459f641f8",
  "schemaVersion": 1,
  "categoryId": 4,
  "taskId": 12,
  "pricingModel": "HOURLY",
  "bookingMode": "INSTANT",
  "createdAt": "2026-12-21T09:00:00Z",
  "expiresAt": "2026-12-21T09:05:00Z",
  "breakdown": {
    "currency": "INR",
    "subtotalMinor": 60000,
    "feeMinor": 1200,
    "taxMinor": 216,
    "discountMinor": 0,
    "totalMinor": 61416,
    "lineItems": [
      { "id": "service", "type": "SERVICE", "label": "Service", "amountMinor": 60000 },
      { "id": "platform_fee", "type": "PLATFORM_FEE", "label": "Platform fee", "amountMinor": 1200 },
      { "id": "tax", "type": "TAX", "label": "Tax on platform fee", "amountMinor": 216 }
    ]
  },
  "appliedOffer": null,
  "assignmentMode": "DIRECT",
  "selectedHelperId": 91
}
```

### 4. Read a quote

`GET /api/v1/bookings/quotes/{quoteId}`

- Authentication: customer bearer JWT with `ROLE_CUSTOMER`; quote ownership is checked.
- Query/body: none.
- Response: same quote shape as the create response.
- Errors: `QUOTE_NOT_FOUND` (404), `QUOTE_EXPIRED` (410), `QUOTE_UNAVAILABLE` or `QUOTE_STALE` (409). Direct helper eligibility is revalidated when the quote is read and before confirmation.

### 5. Confirm a quote

`POST /api/v1/bookings/confirm`

- Authentication: customer bearer JWT with `ROLE_CUSTOMER`; active customer account required.
- Request: the quote ID and a stable idempotency key. Do not send a new helper ID here; confirmation uses the immutable helper selected in the quote snapshot.
- Direct confirmation revalidates task/category/helper eligibility. It stores `assignment_mode=DIRECT` and `selected_helper_id` independently of `helper_id`, then dispatches exclusively to the selected helper.
- Response: existing confirmation receipt. The booking remains `SEARCHING` until the selected helper accepts, reaches `ASSIGNED`, or reaches terminal `NO_HELPER`.

Request/response example:

```json
// request
{ "quoteId": "39f75594-8c98-4f0c-b88e-6ef459f641f8", "idempotencyKey": "direct-quote-39f75594" }

// response
{ "bookingId": 733, "status": "SEARCHING", "quoteId": "39f75594-8c98-4f0c-b88e-6ef459f641f8", "createdAt": "2026-12-21T09:00:05Z" }
```

Use the existing `GET /api/v1/bookings/{bookingId}` and `/api/v1/bookings/{bookingId}/tracking` flow after confirmation. OTP, arrival/readiness, tracking, cancellation, and payment APIs keep their existing contracts.

### Error envelope

Errors follow the backend `ApiError` contract:

```json
{
  "timestamp": "2026-12-21T09:00:00Z",
  "status": 409,
  "code": "HELPER_LOCATION_STALE",
  "message": "The selected helper needs a fresh GPS location",
  "path": "/api/v1/bookings/quote"
}
```

Common direct-booking codes include `INVALID_ASSIGNMENT_MODE`, `INVALID_SELECTED_HELPER`, `SELECTED_HELPER_NOT_ALLOWED`, `DIRECT_SCHEDULED_UNSUPPORTED`, `DIRECT_DISPATCH_UNAVAILABLE`, `DIRECT_HELPER_INELIGIBLE`, `DIRECT_TASK_NOT_ELIGIBLE`, `HELPER_OFFLINE`, `HELPER_LOCATION_STALE`, `HELPER_OUT_OF_COVERAGE`, `HELPER_UNAVAILABLE`, `DIRECT_DURATION_UNAVAILABLE`, `QUOTE_STALE`, `QUOTE_EXPIRED`, and `IDEMPOTENCY_KEY_CONFLICT`.

## Book Again navigation sequence

1. The home CTA opens `/customer/previous-helpers` without parameters.
2. Fetch `RECENT` page 0 and render response rows. Filter changes send the mapped `filter` value and reset the page.
3. Disable Book Again when `bookingEligible` is false; show `eligibilityReasons` in customer-friendly copy. A `RECENT` or `TOP_RATED` row can remain visible when offline.
4. Read `eligibleCategories` from the helper row. Prefer the last completed category/task only if it is still present in that list. If several tasks are eligible, let the customer select one. If none remain, explain that service is unavailable for this helper.
5. Navigate to the existing booking screen with `helperId`, `categoryId`, and `taskId` parameters. Expo route parameters are strings; parse positive safe integers locally. The backend remains authoritative and rechecks every supplied ID.
6. Send the existing dynamic quote request with `bookingMode: "INSTANT"`, `assignmentMode: "DIRECT"`, and `selectedHelperId`. Never submit scheduled direct. If the customer explicitly chooses automatic booking instead, create a new quote with automatic assignment; never silently change mode after a direct failure.
7. Confirm with the quote ID and idempotency key, then route to the existing finding-helper screen with the returned booking ID.
8. If the selected helper rejects, times out, becomes ineligible, or has a conflict, the booking ends with `NO_HELPER`. Show a retry action that returns to helper selection. Do not replace the selected helper automatically.

## TypeScript contracts

```ts
export type PreviousHelpersFilter = 'RECENT' | 'TOP_RATED' | 'AVAILABLE_NOW';

export interface PreviousHelperPage<T> {
  content: T[];
  page: number;
  size: number;
  totalElements: number;
  totalPages: number;
  first: boolean;
  last: boolean;
}

export interface PreviousHelper {
  id: number;
  fullName: string;
  profilePictureUrl: string | null;
  profilePictureVersion: string | null;
  ratingAverage: number | null;
  ratingCount: number;
  online: boolean;
  gpsFresh: boolean;
  bookingEligible: boolean;
  eligibilityReasons: string[];
  eligibleCategories: EligibleCategory[];
  lastBookingAt: string;
  lastCompletedService: LastCompletedService;
  completedBookingCount: number;
}

export interface EligibleCategory {
  categoryId: number;
  categoryName: string;
  tasks: EligibleTask[];
}

export interface EligibleTask {
  taskId: number;
  taskName: string;
  configurationId: number;
  schemaVersion: number;
}

export interface LastCompletedService {
  categoryId: number;
  categoryName: string;
  taskIds: number[];
  taskNames: string[];
}

export interface PreviousHelpersQuery {
  filter?: PreviousHelpersFilter;
  page?: number;
  size?: number;
}

export type AssignmentMode = 'AUTOMATIC' | 'DIRECT';

export interface DirectDynamicQuoteRequest extends DynamicQuoteRequest {
  bookingMode: 'INSTANT';
  assignmentMode: 'DIRECT';
  selectedHelperId: number;
}

export interface DynamicQuoteResponse {
  quoteId: string;
  schemaVersion: number;
  categoryId: number;
  taskId: number;
  pricingModel: string;
  bookingMode: 'INSTANT' | 'SCHEDULED';
  createdAt: string;
  expiresAt: string;
  breakdown: DynamicPriceBreakdown;
  appliedOffer: AppliedBookingOffer | null;
  assignmentMode: AssignmentMode;
  selectedHelperId: number | null;
}

export interface DirectBookingConfirmationRequest {
  quoteId: string;
  idempotencyKey: string;
}

export interface DirectBookingConfirmationResponse {
  bookingId: number;
  status: string;
  quoteId: string;
  createdAt: string;
}

export interface ApiErrorResponse {
  timestamp: string;
  status: number;
  code: string;
  message: string;
  path: string;
  fieldErrors?: Array<{ field: string; message: string }>;
}
```

## V24 and dispatch guarantees

`V24__customer_direct_booking_assignment.sql` adds `assignment_mode` (default `AUTOMATIC`), `selected_helper_id` with a helper-profile foreign key, mode/selection check constraints, and a partial index for direct selections. Existing bookings stay automatic. `selected_helper_id` remains distinct from `helper_id`, which remains the existing accepted/current assignment field. V23 profile-picture schema and URL/version contracts remain unchanged.

Category-level helper authorization is the current MVP policy and remains subject to product-owner confirmation. The schema has no helper-task certification mapping; no such architecture is introduced. No external Google Maps request is made by this workflow.
