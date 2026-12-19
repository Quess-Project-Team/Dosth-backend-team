# Local Backend Development

This setup runs the repository's Spring Boot API, PostgreSQL/PostGIS, Redis, and RabbitMQ on a developer-owned Docker Compose project. It builds the API from the checked-out backend source and keeps database, Redis, and RabbitMQ host ports bound to loopback.

## Fresh developer setup

Requirements:

- Docker Desktop with Compose V2, running
- PowerShell 5.1 or PowerShell 7
- Git
- JDK 21 only when running Maven tests locally; the API image builds with its pinned Java toolchain
- Free ports 8080, 5432, 6379, 5672, and 15672

From PowerShell:

~~~powershell
git clone https://github.com/Quess-Project-Team/Dosth-backend-team.git
Set-Location Dosth-backend-team
git switch main
git pull --ff-only origin main
.\scripts\setup-dev.ps1
.\scripts\start-dev.ps1
.\scripts\check-dev.ps1
~~~

Setup creates the ignored local .env only when it does not already exist. For a fresh project, it generates independent database, broker, JWT, and TOTP credentials. JWT_SECRET and ADMIN_TOTP_ENCRYPTION_KEY are Base64 encodings of 32 random bytes. It never adopts stale terminal DB_PASSWORD, RABBITMQ_PASSWORD, JWT_SECRET, or ADMIN_TOTP_ENCRYPTION_KEY values. If any project volume already exists, setup recovers missing credentials from that project's container configuration or fails without generating replacements. Existing .env values are preserved; missing template values from an interrupted fresh setup are generated only when Docker confirms that no project volumes exist.

The Maps key prompt uses Read-Host -AsSecureString. Enter a server API key belonging to your own Google Cloud project. By default, setup puts GOOGLE_MAPS_ENABLED and GOOGLE_MAPS_API_KEY in the current PowerShell process environment and passes them to Compose; it does not save the Maps key in .env. The key remains available to setup-dev.ps1 and start-dev.ps1 in that terminal until it closes. Pressing Enter without a key fails safely while Maps is enabled. Use -SkipMaps to disable Maps for that terminal and use the existing PostGIS fallback.

You can opt in to local key persistence with .\scripts\setup-dev.ps1 -PersistMapsKey. This explicit switch writes the key into the ignored .env. Existing .env-based Maps configuration remains supported for backward compatibility.

Environment precedence:

1. For GOOGLE_MAPS_ENABLED and GOOGLE_MAPS_API_KEY, valid process environment values take precedence over .env. If neither process nor .env provides a usable key while Maps is enabled, the script prompts securely. Use -PromptForMapsKey to replace a key already in the process environment; use -PersistMapsKey only when you want that new key saved locally.
2. For DB_PASSWORD, RABBITMQ_PASSWORD, JWT_SECRET, ADMIN_TOTP_ENCRYPTION_KEY, workflow settings, API_LAN_BIND_ADDRESS, CORS, and other Compose values, the scripts temporarily load values from the ignored .env before invoking Compose, then restore the terminal's original values. A stale terminal database password therefore cannot override credentials matched to the existing local volume.
3. A process environment key disappears when its terminal closes. A running API container retains its configured environment until the API container is recreated. To change the Maps key without touching infrastructure, use .\scripts\start-dev.ps1 -ApiOnly -PromptForMapsKey; this rebuilds/recreates only api and uses Compose --no-deps.

Users with Docker daemon access can inspect a container's environment. Docker environment variables are convenient for local development but are not a production secret manager. An approved deployment secret manager can inject the same variables at deployment time; do not commit those values or place a server Maps key in Mobile or Admin Web environment files.

The configured backend client uses Places API (New), Geocoding API v4, and Routes API. Existing application defaults remain 90 requests per API per UTC day and 20 Maps requests per user per minute. These are process-local application limits, not Google's authoritative quota. A successful setup only confirms that a key is configured and injected; it does not verify API permissions or make a billable Maps request.

## Services and local addresses

| Service | Address |
| --- | --- |
| Backend API | http://localhost:8080 |
| API base URL | http://localhost:8080/api/v1 |
| API health | http://localhost:8080/actuator/health |
| PostgreSQL/PostGIS | localhost:5432 |
| Redis | localhost:6379 |
| RabbitMQ | localhost:5672 |
| RabbitMQ management | http://localhost:15672 |

Compose retains the service names db, redis, and rabbitmq for container-to-container connections and keeps the repository's PostGIS, Redis, RabbitMQ, volume, and Flyway behavior. The backend API image is built from this checkout and tagged with the Git revision. Dependency image tags stay aligned with the repository: postgis/postgis:16-3.6, redis:7-alpine, and rabbitmq:4-management.

The example local environment enables the approved dispatch, fanout, lifecycle, messaging, and realtime settings from compose.dispatch.uat.yml. It uses the existing policy values and does not change Java business logic. Workflow activation can process persisted bookings or outbox events. If the project already has a PostgreSQL volume, start-dev.ps1 stops before starting unless you explicitly pass -AllowWorkflowRecovery after reviewing that local database.

The project uses named volumes for PostgreSQL, Redis, and RabbitMQ, plus the existing repository upload bind mounts. start-dev.ps1 never removes volumes. stop-dev.ps1 stops only containers that carry both the selected Compose project label and the portable local-dev label; it preserves volumes and durable .env credentials. The Maps key is absent from .env unless -PersistMapsKey was explicitly used.

## Physical Android testing

Localhost-only mode is the default. To add an API binding on an active Wi-Fi or Ethernet IPv4 address while keeping localhost available:

~~~powershell
.\scripts\setup-dev.ps1 -Lan
.\scripts\start-dev.ps1 -Lan
~~~

If several eligible adapters are active, the script asks which address to use. To select one directly, enter an address assigned to an active Wi-Fi or Ethernet adapter:

~~~powershell
$lan = Read-Host 'Current Wi-Fi or Ethernet IPv4 address'
.\scripts\start-dev.ps1 -LanAddress $lan
~~~

The script updates the ignored .env when the saved address is no longer active. It does not change firewall rules. Only the API is bound to the LAN address; all data and broker ports remain loopback-only.

The Mobile API resolver in the checked-out Mobile source selects EXPO_PUBLIC_API_URL_WEB for web and EXPO_PUBLIC_API_URL_NATIVE for native, then falls back to EXPO_PUBLIC_API_URL and finally localhost. The Mobile checkout in this workspace is on a feature branch, so confirm the same resolver in Mobile main before relying on this contract. For the Mobile main checkout, use its own local environment file:

~~~env
EXPO_PUBLIC_API_URL_WEB=http://localhost:8080/api/v1
EXPO_PUBLIC_API_URL_NATIVE=http://YOUR_CURRENT_LAN_IPV4:8080/api/v1
~~~

Expo Web uses localhost. A physical Android device uses the backend laptop's current LAN IPv4 address and must be able to reach that laptop over the same network. The backend check script verifies localhost and, when configured, the selected LAN health URL.

## Admin Web

The Admin Web checkout uses VITE_API_BASE_URL=http://localhost:8080 and serves on port 5174. Its client appends /api/v1 to the configured base. The backend's local CORS allowlist includes localhost:5174 and Expo Web's localhost:8081. check-dev.ps1 sends read-only OPTIONS preflights for both origins and checks the exact allowed origin.

## Refresh only the API

When the Maps key changes, refresh only the API service:

~~~powershell
.\scripts\start-dev.ps1 -ApiOnly -PromptForMapsKey
~~~

This requires db, redis, and rabbitmq to already be running. Compose receives --no-deps, so those services and their volumes are not recreated. The API container receives the new key; if the key was not explicitly persisted, another terminal will prompt again. On a database with enabled workflow flags, the script may require `-AllowWorkflowRecovery`; review its existing bookings and outbox events before opting in, because API startup can process them.

## Existing developer update

Keep your .env and the Compose project name so Docker continues to use the same named database volume. Update the backend branch without resetting the database:

~~~powershell
git status --short --branch
git fetch origin --prune
git switch main
git pull --ff-only origin main
.\scripts\setup-dev.ps1
.\scripts\check-dev.ps1
~~~

On a first update from the older Compose setup, setup can recover existing database, broker, JWT, and TOTP values from the local project's container configuration without printing them. If it cannot recover a value for any persistent volume, it fails rather than generating a replacement. If the existing project has containers without the portable ownership label, start-dev.ps1 refuses to update them unless -AdoptExistingProject is specified. If Maps is not already supplied by the terminal or .env, setup prompts for it securely.

Before passing -AllowWorkflowRecovery, review whether that persistent local database contains bookings or queued events that the enabled lifecycle and messaging consumers may process on startup. Do not use that switch for a shared or production database. If you want to preserve an older local stack without adopting it, leave those containers and volumes in place and use a different Compose project name with free host ports.

Only after reviewing the existing database and deciding to adopt that project, run:

~~~powershell
.\scripts\start-dev.ps1 -AdoptExistingProject -AllowWorkflowRecovery
~~~

To stop a portable local project, provide its explicit project name and confirm it interactively:

~~~powershell
.\scripts\stop-dev.ps1 -ProjectName dosth-backend-team
~~~

This stops only containers created or adopted by the portable setup. It never removes containers or volumes and never changes .env. Do not use Docker commands that delete volumes when updating a development stack.

## Test accounts and provider setup

A fresh database contains no developer accounts. Use the repository's existing local setup documentation and registration flows to create accounts. Admin provisioning requires an existing user row and credentials chosen by the developer; this setup invents no usernames or passwords. Helper dispatch tests need an active, approved helper and a customer account. Real route navigation needs a valid Maps key with the required APIs enabled. Payment uses the existing mock provider by default; real payment credentials and webhook configuration are separate provider setup.

Local health checks do not create accounts, book jobs, consume Maps quota, or test a real payment provider. The regular Maven integration suite uses an explicitly provisioned isolated database and Redis database 15; do not point it at the main local database or shared services.

## Script behavior

- setup-dev.ps1 checks Docker and Compose, creates or validates .env, generates only fresh-project values, securely prompts for Maps when required, optionally persists the Maps key with explicit consent, offers LAN setup, and renders Compose configuration without printing secrets.
- start-dev.ps1 validates settings, prompts for Maps when required, detects host-port conflicts, pulls only the configured dependency images, builds the API, starts the selected project, and invokes health checks. Its -ApiOnly mode uses --no-deps to refresh only the API. It never changes unrelated Compose projects.
- check-dev.ps1 checks API health, Postgres readiness, Redis, RabbitMQ, Maps key injection without displaying the key, workflow flags, localhost and optional LAN access, both browser CORS preflights, Git revision, and API image tag.
- stop-dev.ps1 requires an explicit project name and confirmation, then stops only labeled portable local-dev containers. Persistent volumes and credentials remain in place.
