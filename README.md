# Dosth Backend

**Spring Boot 3 / Java 21 backend foundation for the Dosth On-Demand Services application.**

This repository currently provides the application skeleton, shared error handling, Docker-based infrastructure, health monitoring, automated tests, and CI. Functional APIs (such as booking, dispatch, and payments) will be implemented in later development tasks.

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

**During initial PR review:** If the setup has not yet been merged into `main`, check out the published feature branch after cloning:

```powershell
git fetch origin
git switch feat/backend-initial-setup
```

After the foundation PR is merged, new developers should normally use the team's agreed development branch instead.

Check that you are in the repository root (the folder containing `compose.yaml` and `pom.xml`):

```powershell
Get-ChildItem compose.yaml, Dockerfile, pom.xml, mvnw.cmd
```

## 4. Start the full backend environment (Docker)

**Step 1 — Ensure Docker Desktop is running.** The Docker Engine must be available before starting the containers.

**Step 2 — Validate the Compose file:**

```powershell
docker compose config --quiet
```

No output and a zero exit code mean the Compose configuration parsed successfully.

**Step 3 — Build and start all services:**

```powershell
docker compose up -d --build
```

The first run downloads images and builds the Spring Boot API, so it may take longer than subsequent runs. The Compose project starts these four services:

- `db` — PostgreSQL with PostGIS
- `redis` — Redis
- `rabbitmq` — RabbitMQ with the management interface
- `api` — the Spring Boot backend

**Step 4 — Check container state:**

```powershell
docker compose ps
```

Expected: `db`, `redis`, and `rabbitmq` are **healthy**, and `api` is **Up/running**. Note that `api` may show `Up` rather than `healthy` because no container-level API health check is configured; use the HTTP check below.

**Step 5 — Verify the application:**

```powershell
curl.exe -i http://localhost:8080/actuator/health
```

A successful startup returns **HTTP 200**, with a JSON body like:

```json
{"status":"UP"}
```

A successful health check verifies that the application is responding; it does **not** mean all future feature APIs have been implemented.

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

The generated Spring Boot context test starts a Spring application context and connects to the configured PostgreSQL database. Therefore, **start the infrastructure before running tests**.

**Step 1 — Start just the dependencies:**

```powershell
docker compose up -d --wait db redis rabbitmq
```

**Step 2 — Run the Maven test and verification lifecycle:**

Windows PowerShell:

```powershell
.\mvnw.cmd clean verify
```

Linux/macOS:

```bash
chmod +x mvnw
./mvnw clean verify
```

Expected summary for the current foundation (test count will change as development progresses):

```text
Tests run: 1, Failures: 0, Errors: 0, Skipped: 0
BUILD SUCCESS
```

The Maven Surefire plugin starts test JVMs in **UTC**, avoiding a Windows timezone identifier issue (`Asia/Calcutta`) previously observed with PostgreSQL JDBC. No temporary `JAVA_TOOL_OPTIONS` setting is needed for the test command.

**Do not use `-DskipTests`** when checking whether the branch is ready for review.

## 7. Run Spring Boot directly on Windows (optional development mode)

Use this approach when you want to run or debug Java code from your IDE rather than inside the API container. Docker still hosts PostgreSQL, Redis, and RabbitMQ.

**Step 1 — Stop only the API container** to free local port `8080`:

```powershell
docker compose stop api
```

**Step 2 — Ensure infrastructure is running:**

```powershell
docker compose up -d --wait db redis rabbitmq
```

**Step 3 — Start Spring Boot locally:**

```powershell
.\mvnw.cmd spring-boot:run
```

The default `application.yml` connects to infrastructure exposed on `localhost`. If the local JVM encounters the `Asia/Calcutta` PostgreSQL timezone error, use UTC for that terminal session and restart:

```powershell
$env:JAVA_TOOL_OPTIONS = "-Duser.timezone=UTC"
.\mvnw.cmd spring-boot:run
```

**Step 4 — Check:** Open <http://localhost:8080/actuator/health> or run `curl.exe` as above.

**Step 5 — Stop local Spring Boot:** Press **Ctrl+C** in its terminal. Then, to return to the all-Docker setup:

```powershell
Remove-Item Env:JAVA_TOOL_OPTIONS -ErrorAction SilentlyContinue
docker compose start api
```

Do not run the local API and Docker API simultaneously on port `8080`.

## 8. Rebuild and restart after code changes

If you changed Java code or Maven dependencies and are using the **Docker API**, rebuild the image:

```powershell
docker compose up -d --build api
```

Then check:

```powershell
docker compose logs --tail=100 api
curl.exe http://localhost:8080/actuator/health
```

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

On eligible branch pushes and pull requests targeting `main`, the configured GitHub Actions workflow is intended to:

1. Check out the source and configure Java 21.
2. Validate Docker Compose.
3. Start PostgreSQL, Redis, and RabbitMQ.
4. Run `./mvnw -B clean verify`.
5. Build and start the API container.
6. Poll `/actuator/health` until it responds successfully or the job fails.
7. Print logs on failure and clean up containers.

**CI is not considered green until the workflow actually passes on GitHub.** Local test success alone is not a GitHub Actions result.

## 12. Logs, restart, and shutdown

**View recent API logs:**

```powershell
docker compose logs --tail=100 api
```

**Follow live API logs** (Ctrl+C exits the log viewer without stopping the service):

```powershell
docker compose logs -f api
```

**Restart the API:**

```powershell
docker compose restart api
```

**Stop and remove the containers/network while preserving named data volumes:**

```powershell
docker compose down
```

**Start them again:**

```powershell
docker compose up -d --build
```

**Warning:** `docker compose down -v` also removes named volumes and may delete local database and broker data. Do not run it casually or on shared environments.

## 13. Troubleshooting

| Symptom | Likely cause | Recommended action |
|---|---|---|
| `no configuration file provided` | Terminal is outside the project root | `cd` into the folder containing `compose.yaml` |
| Docker daemon connection error | Docker Desktop/engine not running | Start Docker Desktop; check `docker info` |
| Port `8080` already in use | Local API or another app already listening | `docker compose stop api` for local mode, or stop the conflicting process |
| API container exits or restarts | Spring Boot startup error | `docker compose logs --tail=100 api` |
| `curl` cannot connect | API not ready/running | Check `docker compose ps`, then API logs |
| `FATAL: invalid value for parameter "TimeZone": "Asia/Calcutta"` | Windows JVM timezone rejected by PostgreSQL | For tests, use the configured Surefire UTC setting; for manual app runs, use the documented UTC environment override |
| `No migrations found` | Schema migrations have not yet been supplied | Expected during foundation phase; coordinate with database developer |
| Test cannot connect to PostgreSQL | Database infrastructure is stopped/unhealthy | `docker compose up -d --wait db redis rabbitmq` |
| GitHub Packages Flyway metadata warning (401) | A separate Maven repository may require access | If build still succeeds, record the warning; if resolution fails, inspect Maven repository settings |

## 14. Development guidelines

- Make changes on the team-assigned feature branch and raise a pull request for review.
- Run `./mvnw clean verify` (or the Windows wrapper) before requesting review.
- Keep database changes in reviewed Flyway migrations, coordinated with the database owner.
- Keep API validation and error responses consistent with the shared error model.
- Never commit `target/`, `.env`, passwords, API keys, or other secrets.
- Verify the Docker API health endpoint after changes to deployment configuration.

---

**Current status:** Initial backend foundation is implemented and has passed local Docker health and Maven context-test checks. Additional application endpoints, schema migrations, and CI acceptance are tracked separately as the team develops the project.
