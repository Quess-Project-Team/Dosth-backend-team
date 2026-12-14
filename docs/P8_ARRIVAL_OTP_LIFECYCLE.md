# P8 arrival, readiness and service commencement

Lifecycle activation remains disabled by default. This change requires the merged P7
foundation, additive V15 migration, existing Redis OTP display encryption and an
explicitly approved lifecycle configuration. No environment or deployment file is changed.

## Mobile contract

1. The assigned Helper submits location through `POST /api/v1/helpers/location` and calls
   `POST /api/v1/bookings/{id}/en-route`, followed by
   `POST /api/v1/bookings/{id}/arrived`.
2. Arrival uses server-side presence, location capture time, freshness, accuracy and
   PostGIS distance from the booking service location. Radius, accuracy and age limits
   come from the existing `helper.workflows.lifecycle` policy. Arrival retries preserve
   the original validated server timestamp for the current assignment generation.
3. The owning Customer confirms readiness with
   `POST /api/v1/bookings/{id}/readiness` and JSON `{"expected_generation":0}`,
   using the current assignment generation rather than a fixed zero.
4. The response has the existing Customer start-code shape: `booking_id`, `code`,
   `expires_at`, `message`. Readiness and code responses use `Cache-Control: no-store`.
   Only the owning Customer can retrieve the code.
5. `GET /api/v1/bookings/{id}/start-code` retrieves the active code without rotating it.
   With lifecycle enabled it cannot issue a code before validated arrival and readiness.
6. `POST /api/v1/bookings/{id}/start-code/regenerate` accepts
   `{"expected_generation":0}`. Explicit regeneration enforces cooldown and the
   issuance-window budget. It never resets verification failures or unlocks a session.
7. The assigned Helper submits `{"code":"123456"}` to the existing
   `POST /api/v1/bookings/{id}/start`. Successful verification and service start
   commit together. A successful retry returns the existing service start.

Mobile must handle `ARRIVAL_LOCATION_REQUIRED`, `OUTSIDE_ARRIVAL_RADIUS`,
`VALIDATED_ARRIVAL_REQUIRED`, `CUSTOMER_READINESS_REQUIRED`,
`ASSIGNMENT_GENERATION_REQUIRED`, `JOB_OTP_NOT_ISSUED`, `JOB_OTP_EXPIRED`,
`JOB_OTP_REGENERATION_COOLDOWN`, `JOB_OTP_ISSUANCE_LIMIT` and `JOB_OTP_REJECTED`,
as well as existing authorization and generation-conflict responses. Refresh assignment
state after reassignment; repeat arrival and readiness for the new generation. Never
persist or log the code. No Mobile or Admin Web implementation is included here.

## Preserved policy and concurrency

The reconstructed source policy is unchanged: OTP validity 300 seconds, regeneration
cooldown 60 seconds, issuance window 900 seconds and maximum four issuances per window.
These are configurable through `helper.workflows.otp`; validation retains the original
approved bounds. Activation still requires the existing policy approval gates and exactly
five verification attempts. Arrival policy has no new production values.

Booking locks serialize readiness, issuance, verification and cancellation. Session
generation checks reject stale assignments. P7 cancellation cleanup retains its
verifier-specific after-commit Redis invalidation, including rollback and same-transaction
reassignment behavior. Lifecycle-disabled issuance and regeneration retain legacy behavior.

## Migration and deployment

V15 adds only nullable `otp_last_issued_at`, nullable `otp_issue_window_started_at` and
nonnegative `otp_issue_count` with default zero to `job_sessions`. V1 through V14 are
unchanged. The lifecycle startup guard now requires V15. Apply migrations through the
normal deployment process before enabling lifecycle; PostgreSQL/PostGIS and Redis must
be available. Application rollback can leave these additive columns in place while
lifecycle stays disabled; no destructive down migration is supplied.

The guarded migration tests cover a fresh V1–V15 schema and staged V12→V13→V14→V15
upgrades, preserving applied checksums, existing booking/payment data and OTP attempts.
Run them only through the existing isolated-test runner with a provisioned
`dosth_helper_mobile_test_*` database and reserved Redis database 15. Passing compilation
does not establish migration or runtime compatibility.

## Publication boundary

Payment, billing, settlement, ledger, Mobile, Admin Web and P9 notification reliability
implementations are excluded. Shared CI and the PR #44 test runner are unchanged.
Do not publish until arrival/OTP tests, P7 regressions, migration tests and the complete
backend suite execute successfully against existing isolated resources.
