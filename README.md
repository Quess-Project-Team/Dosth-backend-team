# Dosth Backend

**Spring Boot 3 / Java 21 backend foundation for the Dosth On-Demand Services application.**

This repository provides the Dosth backend APIs, Docker-based development infrastructure, health monitoring, automated tests, and CI.

## 1. Technology stack

| Component | Technology | Role |
|---|---|---|
| Backend | Java 21, Spring Boot 3.5.16 | REST API application |
| Build | Maven Wrapper | Reproducible Maven commands |
| Persistence | Spring Data JPA / Hibernate | Database access layer |
| Database | PostgreSQL 16 + PostGIS | Primary data and future geospatial queries |
| Migration | Flyway | Version-controlled database changes |
| Cache | Redis 7 | Future caching and temporary operational state |
| Messaging | RabbitMQ 4 | Future asynchronous processing |
| Monitoring | Spring Boot Actuator | Application health endpoint |
| Containers | Docker Compose | Local multi-service environment |
| CI | GitHub Actions | Automated build, tests, and startup verification |

## 2. Prerequisites

### Option A: Run the complete application using Docker (recommended)

Install:

1. **Git**, to clone the repository.
2. **Docker Desktop**, with the Docker Engine running in **Linux containers** mode and Docker Compose available.
3. **VS Code or another editor** (optional).

Java and Maven do **not** need to be installed on the host when using the Docker-only workflow: the application Dockerfile builds the JAR inside a Java 21 container.

Open **Windows PowerShell** and check:

```powershell
git --version
docker --version
docker compose version
docker info
```

All commands must complete successfully. Start Docker Desktop first if `docker info` cannot connect to the engine.

### Option B: Run Maven tests or the API directly on your computer

In addition to Docker and Git, install **JDK 21** and verify:

```powershell
java -version
$env:JAVA_HOME
```

The Maven Wrapper (`mvnw.cmd` on Windows, `./mvnw` on Linux/macOS) is included in this repository, so a separate global Maven installation is not required.

## 3. Clone and open the project

Open PowerShell and navigate to the folder where you keep development projects:

```powershell
cd D:\Quess-Projects
git clone https://github.com/Quess-Project-Team/Dosth-backend-team.git
cd Dosth-backend-team
```

**Repository access:** This may be a private team repository. You must be granted access and authenticated with GitHub before cloning.

**During an open PR review:** If you need to try an unmerged change, check out that PR's published branch after cloning:

```powershell
git fetch origin
git switch --track origin/feat/your-branch-name
```

For the standard developer setup, pull the latest Backend `main` before continuing:

```powershell
git switch main
git pull --ff-only origin main
```

Check that you are in the repository root (the folder containing `compose.yaml` and `pom.xml`):

```powershell
Get-ChildItem compose.yaml, Dockerfile, pom.xml, mvnw.cmd
```

## 4. Start the full backend environment (Docker)

Use the tracked PowerShell setup and lifecycle scripts. They create an ignored local `.env`, generate fresh development secrets when safe, securely prompt for a Google Maps server key when enabled and unavailable, validate Compose without printing configuration, and start PostgreSQL/PostGIS, Redis, RabbitMQ, and the API.

```powershell
.\scripts\setup-dev.ps1
.\scripts\start-dev.ps1
.\scripts\check-dev.ps1
```

Setup does not start or recreate services. On an existing project, review the local database before opting into the workflow recovery and project adoption switches described in [Local Backend Development](docs/LOCAL_DEVELOPMENT_SETUP.md). To change only the Maps key, run `start-dev.ps1 -ApiOnly -PromptForMapsKey`; this refreshes only the API container.

The secure Maps key prompt uses `Read-Host -AsSecureString`. The key stays in the current PowerShell process by default. A process variable disappears when its terminal closes, while a running container keeps its configured environment until that container is recreated. Docker daemon users can inspect container environment variables, so this local workflow is not a production secret manager. See [Local Backend Development](docs/LOCAL_DEVELOPMENT_SETUP.md) for precedence, LAN access, and production secret injection details.

The API health endpoint is <http://localhost:8080/actuator/health>. The API is available under <http://localhost:8080/api/v1>.

## 5. Verify each infrastructure service (optional checks)

Run the following commands from the repository root while the containers are running.

### PostgreSQL / PostGIS

```powershell
docker compose exec db psql -U dosth -d dosth -c "SELECT version();"
docker compose exec db psql -U dosth -d dosth -c "SELECT postgis_version();"
```

The first command checks the database connection; the second verifies PostGIS is enabled in the `dosth` database. If the second reports that `postgis_version()` does not exist, ask the database owner to check extension initialization rather than creating migrations independently.

### Redis

```powershell
docker compose exec redis redis-cli ping
```

Expected: `PONG`.

### RabbitMQ

```powershell
docker compose exec rabbitmq rabbitmq-diagnostics -q ping
```

Management console: <http://localhost:15672>. For the local development login, check `RABBITMQ_DEFAULT_USER` and `RABBITMQ_DEFAULT_PASS` in `compose.yaml` or their environment overrides. Do not reuse development credentials in production.

## 6. Run tests locally

The full integration suite requires a dedicated, explicitly provisioned `dosth_helper_mobile_test_*` PostgreSQL database and reserved Redis logical database 15. Do not point it at the main local database or shared services. Use the guarded `scripts/test-helper-mobile.ps1` runner only after that isolated test environment has been approved and provisioned. GitHub Actions provisions isolated resources for CI. Do not use `-DskipTests` when checking whether a branch is ready for review.

Scheduled capacity keeps the existing safety-buffer calculation for helper pools of two or more. When exactly one eligible helper exists and the configured safety buffer is below 100%, capacity may admit one unit and fulfilment confidence remains `LOW`. No replacement helper is guaranteed if that sole helper becomes unavailable before the booking.

For separately isolated local containers, the runner accepts non-default loopback ports and verifies each named container's `com.dosth.test.isolation` label and published port before testing. It checks the requested PostgreSQL database and public schema, PostGIS availability, and that Redis DB 15 is empty; it does not create or clean containers, databases, or volumes. Supply `SPRING_DATASOURCE_PASSWORD`, `SPRING_RABBITMQ_USERNAME`, and `SPRING_RABBITMQ_PASSWORD` through the calling PowerShell process with test-only credentials. Example:

```powershell
.\scripts\test-helper-mobile.ps1 `
  -TestDatabaseUrl 'jdbc:postgresql://127.0.0.1:25432/dosth_helper_mobile_test_scheduled_capacity' `
  -TestDatabaseUsername 'dosth_test' `
  -PostgresContainerName 'dosth_scheduled_capacity_test_pg_20261230' `
  -RedisContainerName 'dosth_scheduled_capacity_test_redis_20261230' `
  -RabbitMqContainerName 'dosth_scheduled_capacity_test_rabbit_20261230' `
  -TestIsolationLabel 'dosth-scheduled-capacity-20261230' `
  -RedisPort 26379 -RabbitMqPort 25672 -Verify
```

On Windows, if `mvnw.cmd` cannot start, pass the full path to an installed Maven `mvn.cmd` with `-MavenExecutable`.

## 7. Run Spring Boot directly on Windows (advanced)

The portable setup is designed for the Docker API. It keeps durable local credentials in ignored `.env` and injects them only during the guarded Compose operation; it does not export those credentials for a separately launched JVM. Running Spring Boot directly therefore needs a separately approved local secret-injection method and is outside the quick-start path. Keep Docker as the API runtime for the workflow documented here.

## 8. Rebuild and restart after code changes

If you changed Java code or Maven dependencies and are using the Docker API, refresh only the API service:

```powershell
.\scripts\start-dev.ps1 -ApiOnly
```

To change the Maps key, add `-PromptForMapsKey`; the script prompts securely and uses Compose `--no-deps`, so PostgreSQL, Redis, and RabbitMQ are not recreated. Then verify with `scripts/check-dev.ps1`.

Editing Java source files does not automatically update an existing built container unless you use a dedicated hot-reload setup.

## 9. Service ports and configuration

| Service | Local address | Purpose |
|---|---|---|
| Spring Boot | `http://localhost:8080` | API and health endpoint |
| PostgreSQL | `localhost:5432` | Relational/geospatial database |
| Redis | `localhost:6379` | Cache/temporary state |
| RabbitMQ AMQP | `localhost:5672` | Application messaging |
| RabbitMQ UI | `http://localhost:15672` | Local management console |

These ports are published on `127.0.0.1` for local development in the current Compose configuration.

The default Spring Boot configuration is in `src/main/resources/application.yml`. Useful environment variables include:

| Variable | Purpose | Default when running locally |
|---|---|---|
| `DB_URL` | JDBC database URL | `jdbc:postgresql://localhost:5432/dosth` |
| `DB_USERNAME` | Database user | `dosth` |
| `DB_PASSWORD` | Database password | Local-development value from project configuration |
| `REDIS_HOST` | Redis hostname | `localhost` |
| `RABBITMQ_HOST` | RabbitMQ hostname | `localhost` |
| `RABBITMQ_USER` | RabbitMQ username | `dosth` |
| `RABBITMQ_PASSWORD` | RabbitMQ password | Local-development value from project configuration |

Inside Compose, the API reaches its dependencies using Docker service hostnames (`db`, `redis`, `rabbitmq`), not `localhost`. Review `compose.yaml` for the exact container environment mapping.

**Security:** Development defaults are not production secrets. Do not commit real credentials or `.env` files. Changing credentials for an already initialized database/RabbitMQ volume may require coordinated reconfiguration; changing a Compose environment variable does not necessarily update existing stored credentials.

## 10. Project structure

```text
Dosth-backend-team/
|-- .github/workflows/backend-ci.yml   # CI workflow
|-- .mvn/wrapper/                     # Maven Wrapper configuration
|-- src/
|   |-- main/
|   |   |-- java/com/dosth/backend/
|   |   |   |-- DosthBackendApplication.java
|   |   |   |-- auth/ users/ helpers/ kyc/
|   |   |   |-- catalog/ bookings/ dispatch/ jobs/
|   |   |   |-- billing/ payments/ ratings/
|   |   |   |-- notifications/ disputes/ admin/ audit/
|   |   |   `-- common/
|   |   |       |-- config/
|   |   |       |-- dto/
|   |   |       `-- exception/
|   |   |           |-- ApiError.java
|   |   |           `-- GlobalExceptionHandler.java
|   |   `-- resources/
|   |       |-- application.yml
|   |       `-- db/migration/           # Flyway migrations added separately
|   `-- test/java/com/dosth/backend/
|       `-- DosthBackendApplicationTests.java
|-- Dockerfile
|-- compose.yaml
|-- pom.xml
|-- mvnw
|-- mvnw.cmd
`-- README.md
```

Many feature folders currently contain package declarations/placeholders only. This README documents the **foundation**, not a finished booking or payment API.

### Database migration ownership

Flyway is configured to read SQL files from `src/main/resources/db/migration`. The initial schema, V1 migration, and seed data belong to the assigned database developer. **Do not create an empty or competing V1 file to silence a warning.** Until migrations are added, Flyway may log `No migrations found` without preventing the application from starting.

Hibernate schema generation is disabled using `ddl-auto: none` so that schema changes can be governed by Flyway migrations.

## 11. CI workflow

Workflow file: `.github/workflows/backend-ci.yml`.

On eligible `main`, `feat/**`, and `chore/**` pushes and pull requests targeting `main`, GitHub Actions:

1. Checks out the source and configures Java 21.
2. Generates and masks CI-only credentials, validates the safe `.env.example`, base and LAN Compose configurations, and the PowerShell scripts.
3. Starts PostgreSQL, Redis, and RabbitMQ and provisions a dedicated test database plus Redis DB 15.
4. Runs the guarded `test-helper-mobile.ps1` verification.
5. Builds and starts the API container with Maps disabled.
6. Polls `/actuator/health` until it responds successfully or the job fails.
7. Prints logs on failure and cleans up CI containers.

**CI is not considered green until the workflow actually passes on GitHub.** Local test success alone is not a GitHub Actions result.

## 12. Logs, restart, and shutdown

Inspect or follow API logs with:

```powershell
docker compose logs --tail=100 api
```

Stop the portable project while preserving its volumes:

```powershell
.\scripts\stop-dev.ps1 -ProjectName dosth-backend-team
```

To start it again, review the existing-database workflow guidance in [Local Backend Development](docs/LOCAL_DEVELOPMENT_SETUP.md), then run `scripts/start-dev.ps1`. The setup scripts never remove named volumes. Do not use `docker compose down -v` for routine updates; it deletes persistent local data.

## 13. Troubleshooting

| Symptom | Likely cause | Recommended action |
|---|---|---|
| `no configuration file provided` | Terminal is outside the project root | `cd` into the folder containing `compose.yaml` |
| Docker daemon connection error | Docker Desktop/engine not running | Start Docker Desktop; check `docker info` |
| Port `8080` already in use | Local API or another app already listening | Identify the owning process or Docker project before changing it; see [Local Backend Development](docs/LOCAL_DEVELOPMENT_SETUP.md) |
| API container exits or restarts | Spring Boot startup error | `docker compose logs --tail=100 api` |
| `curl` cannot connect | API not ready/running | Check `docker compose ps`, then API logs |
| `FATAL: invalid value for parameter "TimeZone": "Asia/Calcutta"` | Windows JVM timezone rejected by PostgreSQL | For tests, use the configured Surefire UTC setting; for manual app runs, use the documented UTC environment override |
| `No migrations found` | Schema migrations have not yet been supplied | Expected during foundation phase; coordinate with database developer |
| Test cannot connect to PostgreSQL | Dedicated test infrastructure is not available | Confirm the isolated test database and Redis DB 15 are approved and provisioned; never target the main local database |

| GitHub Packages Flyway metadata warning (401) | A separate Maven repository may require access | If build still succeeds, record the warning; if resolution fails, inspect Maven repository settings |

## 14. Development guidelines

- Make changes on the team-assigned feature branch and raise a pull request for review.
- Run the approved isolated test workflow before requesting review; never target a shared or main local database.

- Keep database changes in reviewed Flyway migrations, coordinated with the database owner.
- Keep API validation and error responses consistent with the shared error model.
- Never commit `target/`, `.env`, passwords, API keys, or other secrets.
- Verify the Docker API health endpoint after changes to deployment configuration.

---

**Current status:** Initial backend foundation is implemented and has passed local Docker health and Maven context-test checks. Additional application endpoints, schema migrations, and CI acceptance are tracked separately as the team develops the project.
