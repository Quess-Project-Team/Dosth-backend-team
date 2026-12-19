# Optional Google Maps backend

The Spring Boot configuration defaults Google Maps to disabled; the local Docker `.env.example` enables it and the setup script requires a developer key before startup. Missing credentials never trigger a startup request to Google. Existing PostGIS matching, coverage validation, dispatch ranking, reservations, cancellation, arrival, readiness, OTP, notifications, pricing and payments retain their authority. Routes are informational and never update `committed_arrival_eta`.

## Developer credentials

Use a personal Demo Key only for authorized local prototyping with synthetic data. Each developer obtains their own credential; never share it, paste it into chat, or commit it. The Docker developer setup accepts it through a hidden PowerShell prompt, keeps it in process memory by default, and can save it to ignored `.env` only with the explicit `-PersistMapsKey` switch. Existing process values are reused without a second prompt. See [Local Backend Development](LOCAL_DEVELOPMENT_SETUP.md) for precedence, container recreation, and Docker visibility details. Organization-owned, appropriately restricted credentials and deployment approval are required for production. Browser rendering credentials are separate from this server-side secret. No frontend or native SDK integration is included.

For the normal Docker developer workflow, from the Backend repository root:

```powershell
.\scripts\setup-dev.ps1
.\scripts\start-dev.ps1
```

The script uses `Read-Host -AsSecureString` when Maps is enabled and no key is available. Do not echo environment variables or enable HTTP header logging, environment dumps, process dumps or Actuator configuration-value exposure. Environment variables are process secrets, not a vault. A running container retains its configured value until recreated.

To disable Maps for a terminal session and use the PostGIS fallback:

```powershell
.\scripts\setup-dev.ps1 -SkipMaps
```

Normal mode needs neither variable. Enabled mode with no key returns `MAPS_MISSING_CREDENTIAL` for lookup APIs; booking routes can return the PostGIS fallback. Disabled mode returns `MAPS_FEATURE_DISABLED` for lookups and can return a booking fallback. A present key does not enable the feature.

Configuration under `google.maps`:

| Property | Default | Bounds |
|---|---:|---|
| enabled | false | Explicit activation |
| api-key | empty | Local environment only |
| connect-timeout-ms | 1000 | 1–10000 |
| read-timeout-ms | 2000 | 1–10000 |
| daily-budget-per-api | 90 | 1–10000; retain conservative Demo defaults |
| requests-per-user-per-minute | 20 | 1–120 |

There are separate daily groups for Places New (autocomplete and details), Geocoding v4 (forward and reverse) and Compute Routes. All accepted attempts count, including upstream failures. Counters are synchronized, process-local and reset at UTC day/minute boundaries. Restarting the process resets counters; multiple instances do not share accounting. These counters are not authoritative Google quota. The per-user limit spans all three services. At most 4096 user counters are retained per minute; excess new users receive 429. No automatic retries occur.

The current [Demo Key documentation](https://developers.google.com/maps/demo-key), checked 2026-12-14, supports Places New, Geocoding v4 and Compute Routes, with 100 daily requests per supported API and no billing enrollment. Availability, account eligibility and limits can change. Compute Route Matrix and native Android/iOS SDK support are not assumed. No billing activation is part of this implementation.

## API contracts

All routes require the existing bearer access token and exactly one CUSTOMER or HELPER role. Customers must be active; Helpers must be active and approved. ADMIN and anonymous consumption are denied. The existing global `ApiError` envelope handles failures. Successful responses use normal camelCase JSON and `Cache-Control: no-store`.

| Method and path | Input | Result |
|---|---|---|
| POST `/api/v1/maps/places/autocomplete` | `{"input":"Synthetic address"}`; 3–200 characters | provider, suggestions (`placeId`, `text`), resultStatus |
| GET `/api/v1/maps/places/{placeId}` | ID: 1–256 ASCII letters, digits, `_` or `-` | placeId, formattedAddress, location, attributions |
| POST `/api/v1/maps/geocode` | `{"address":"Synthetic address"}`; 3–500 characters | provider, results, ambiguous, resultStatus |
| POST `/api/v1/maps/reverse-geocode` | `{"latitude":20.0,"longitude":85.0}` | Same geocode result |
| GET `/api/v1/maps/bookings/{id}/route` | Positive booking ID | Authorized route or explicit direct-distance fallback |

JSON bodies are limited to 2048 bytes, including chunked requests. Coordinates must be finite and within latitude ±90 and longitude ±180. Control characters in address input are rejected. No user-controlled upstream URLs are accepted. Google requests use fixed HTTPS hosts, credential headers, narrow field masks and bounded response bodies; redirects are disabled. No raw responses, addresses or route geometry are persisted or cached by this feature.

Autocomplete/geocoding return empty lists with `resultStatus: EMPTY_RESULT` when the provider supplies no results. Geocoding sets `ambiguous: true` for multiple candidates; callers choose a result explicitly. Place details carry provider attribution. Google address resolution does not establish DOSTH coverage: use the existing Customer location validation contract before booking. Future clients must honor [Places policies](https://developers.google.com/maps/documentation/places/web-service/policies), [Geocoding policies](https://developers.google.com/maps/documentation/geocoding/policies) and [Routes policies](https://developers.google.com/maps/documentation/routes/policies), including Google Maps/provider attribution and display restrictions; do not render provider strings as trusted HTML or open unvalidated attribution URLs.

Road route example (illustrative, not live evidence):

```json
{"provider":"GOOGLE","distanceType":"ROAD","distanceMeters":2400,"durationSeconds":480,"encodedPolyline":"encoded-provider-geometry","assignmentGeneration":1,"locationFresh":true,"calculatedAt":"2026-12-14T10:00:00Z","degradedReason":null}
```

Fallback example (illustrative):

```json
{"provider":"POSTGIS","distanceType":"STRAIGHT_LINE","distanceMeters":1800,"durationSeconds":null,"encodedPolyline":null,"assignmentGeneration":1,"locationFresh":true,"calculatedAt":"2026-12-14T10:00:00Z","degradedReason":"FEATURE_DISABLED"}
```

Only the booking Customer or currently assigned Helper can request a route, in ASSIGNED or EN_ROUTE state. The assigned Helper must remain active and approved, online and fresh under existing presence settings. Routes originate from existing Redis presence; destination comes from the booking. PostGIS calculates direct distance. Unknown, offline, stale or unauthorized locations do not produce a fallback or fabricated ETA.

A short repeatable-read transaction checks participant, state, assignment generation, destination and presence. It completes before the provider call. A second independent transaction rechecks them before returning; reassignment, cancellation, account restriction, destination changes or location updates invalidate the result. Location updates require another request. A caller's existing transaction is rejected with 409 `MAPS_TRANSACTION_NOT_ALLOWED`; suspending it would retain its locks. No Google call occurs in lifecycle, tracking, GPS, dispatch, OTP or notification handlers. Revalidation establishes a current snapshot, not a durable guarantee against a later booking change; clients must reconcile authoritative booking state.

Provider unavailability uses HTTP 503 and a sanitized `MAPS_` code: FEATURE_DISABLED, MISSING_CREDENTIAL, INVALID_CREDENTIAL, UNSUPPORTED_OPERATION, HTTP_401, HTTP_403, HTTP_429, HTTP_5XX, PROVIDER_UNAVAILABLE, NETWORK_TIMEOUT, TLS_FAILURE, DNS_FAILURE, EMPTY_RESULT, MALFORMED_RESPONSE or QUOTA_EXHAUSTED. Invalid-key ErrorInfo metadata is classified without retaining provider messages. Eligible booking requests fall back for these failures. Application per-user throttling returns 429 `MAPS_RATE_LIMIT` and does not call Google. Invalid inputs return 400; unavailable booking states, stale locations and assignment changes return 409; ownership denial uses existing participant/booking errors. Provider failure never grants access.

## Isolated local execution (requires separate runtime authorization)

No live backend or Google requests were authorized as part of implementation. Do not use the default main `dosth` database. The proposed `dosth_helper_mobile_test_maps_dev` database must first be separately authorized and provisioned/verified; these commands do not create it. Verify its identity, schema, migration compatibility, ownership and exclusivity, and reserve Redis 15 plus a unique key namespace. Do not run concurrent test suites against that Redis reservation. Use dedicated test messaging configuration or keep messaging/realtime/workflows disabled; never attach to shared application consumers.

After separate approval, from the backend repository, PowerShell:

```powershell
# Prerequisites: verified isolated database, existing services, local auth secrets.
$env:SPRING_DATASOURCE_URL = 'jdbc:postgresql://127.0.0.1:5432/dosth_helper_mobile_test_maps_dev'
$env:SPRING_DATA_REDIS_DATABASE = '15'
$env:HELPER_MOBILE_REDISKEYPREFIX = 'dosth:helper-mobile:maps-dev-local:'
$env:SERVER_PORT = '8082'
$env:PAYMENT_GATEWAY_PROVIDER = 'mock'
$env:HELPER_WORKFLOWS_ENABLED = 'false'
$env:HELPER_MESSAGING_ENABLED = 'false'
$env:HELPER_REALTIME_ENABLED = 'false'
# Set existing required JWT_SECRET and ADMIN_TOTP_ENCRYPTION_KEY securely too.
# Leave Google variables absent for normal mode, or inject them above.
.\mvnw.cmd -o spring-boot:run
```

Flyway startup may create/migrate only this approved isolated target. Never disable checksums, repair history or modify V1–V15. Check resource URLs before launch. Existing booking route fixtures must be synthetic, assigned and online; lifecycle activation and fixtures require their own approved policy/setup. This command has not been live-run. An offline Maven plugin/cache miss requires an explicitly approved dependency download, not configuration edits.

The portable `compose.yaml` forwards Maps settings to the API, but its standard project uses the main local `dosth` database. Do not use that project for this isolated demonstration. A separate isolated Compose project or authorized host JVM needs its own reviewed datasource, storage, messaging and secret configuration. Production deployment can inject the same variables through an approved secret manager. Restarting the main local API is not part of this isolated demonstration.

## Verification and future smoke checks

Deterministic tests never require a real key. From the repository, PowerShell:

```powershell
.\mvnw.cmd -o -B '-Dtest=GoogleMaps*Test,Maps*Test,BookingRouteServiceTest' test
# Only after verifying and reserving existing isolated PostgreSQL/Redis/RabbitMQ:
.\scripts\test-helper-mobile.ps1 -TestDatabaseUrl 'jdbc:postgresql://127.0.0.1:5432/dosth_helper_mobile_test_p9_9ad257d3110e' -Verify
```

The existing runner pins the datasource and Redis 15, selects mock payments and preserves shared scripts. New integration tests use a private schema and unique Redis prefix; their Google client is mocked. They verify real transaction boundaries and row-lock release, direct-distance fallback, former-Helper rejection, generation/cancellation changes during provider work, staleness and account restrictions. Existing P1–P9 tests remain unchanged.

After explicit live-test authorization, launch only the isolated host process on 8082, obtain a synthetic test account access token through existing authentication, and use `Invoke-RestMethod` with a securely obtained bearer token against each endpoint. Check disabled, missing-key, valid-key and failure modes; one valid synthetic request per service is sufficient to conserve quota. Compare road and direct-distance labels, validate returned attribution, and confirm the route rechecks authorization after a synthetic reassignment. Never invent successful provider results. Do not record keys, tokens or raw provider payloads in evidence. Stop the isolated process and clear credentials afterward. No mobile/Admin startup or frontend modifications are included in this backend-only PR.

Official request references: [autocomplete](https://developers.google.com/maps/documentation/places/web-service/place-autocomplete), [details](https://developers.google.com/maps/documentation/places/web-service/place-details), [Geocoding v4](https://developers.google.com/maps/documentation/geocoding/geocoding), [reverse geocoding](https://developers.google.com/maps/documentation/geocoding/reverse-geocoding), [Compute Routes](https://developers.google.com/maps/documentation/routes/compute_route_directions).
