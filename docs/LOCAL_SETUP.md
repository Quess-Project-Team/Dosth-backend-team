# Dosth backend - local setup (Windows / PowerShell)

This guide takes you from a fresh `git clone` to a running backend with a working admin login. Every command is meant to be run in PowerShell from the repository root.

## Quick start (fresh clone)

```powershell
git clone https://github.com/Quess-Project-Team/Dosth-backend-team.git
cd Dosth-backend-team
.\scripts\setup-dev-secrets.ps1
```

Now close PowerShell, open a NEW PowerShell window in the same folder (this loads the secrets), then:

```powershell
docker compose up -d --build
curl.exe http://localhost:8080/actuator/health
```

Expected: `{"status":"UP"}` (the first start takes a few minutes while Maven downloads dependencies; if curl says "Empty reply", wait 30 seconds and retry).

Everything below explains each step and the extra things you may need (sample data, tests, creating an admin, troubleshooting).

## 1. Prerequisites

- Git
- JDK 21 - check with `java -version` (must say 21)
- Docker Desktop, running (the whale icon must not say "starting")
- PowerShell (Windows PowerShell 5.1 or PowerShell 7)
- These ports free on your machine: 8080 (API), 5432 (PostgreSQL), 6379 (Redis), 5672 (RabbitMQ)

## 2. Get the code

```powershell
git clone https://github.com/Quess-Project-Team/Dosth-backend-team.git
cd Dosth-backend-team
git checkout main
git pull
```

To work on a feature, create your own branch from an up-to-date main. Branch names must start with `feat/`, `fix/` or similar; CI watches `feat/**` pushes and all pull requests to `main`:

```powershell
git checkout -b feat/your-feature-name
```

## 3. One-time secrets

The backend needs two secrets at startup. They are never committed and there is no `.env` file; each developer generates their own on their own machine.

| Variable | What it is for |
| --- | --- |
| `JWT_SECRET` | signs the login tokens |
| `ADMIN_TOTP_ENCRYPTION_KEY` | encrypts admins' authenticator secrets in the database |

Run the setup script once per machine:

```powershell
.\scripts\setup-dev-secrets.ps1
```

The script generates random values, saves them to your Windows user environment, never overwrites existing values and never prints them. If PowerShell blocks the script ("running scripts is disabled"), run this and then run the script again:

```powershell
Set-ExecutionPolicy -Scope Process Bypass
```

Then open a NEW PowerShell window (and restart VS Code / your IDE), because already-open windows do not see new variables. Check (prints lengths only, never the values):

```powershell
$env:JWT_SECRET.Length; $env:ADMIN_TOTP_ENCRYPTION_KEY.Length
```

Expected output: `44` and `44`. If you see `0`, you are in an old window.

Important: never change `ADMIN_TOTP_ENCRYPTION_KEY` after admins have enrolled an authenticator, because their stored authenticator secrets could no longer be decrypted. Your secrets are per machine: another developer's database cannot be opened with your key and vice versa.

## 4. Start the services

Start everything (database, Redis, RabbitMQ and the API):

```powershell
docker compose up -d --build
```

Or start only the infrastructure and run the API yourself from the IDE:

```powershell
docker compose up -d db redis rabbitmq
```

Check that everything is healthy:

```powershell
docker compose ps
curl.exe http://localhost:8080/actuator/health
```

The database schema is created automatically by Flyway when the API (or the tests) first start. Redis must be running because the admin login rate limiter uses it.

Useful while developing:

```powershell
docker compose logs -f api      # follow the API log (Ctrl+C to stop following)
docker compose up -d --build api   # rebuild and restart only the API after code changes
```

## 5. Run the tests

The tests need db, redis and rabbitmq running (section 4):

```powershell
.\mvnw.cmd -B clean verify
```

Expected: `BUILD SUCCESS` and 0 failures. Run this before every push; it is the same check CI runs.

## 6. Load the dev sample data (optional, local only)

`database-design/dev-seed-data.sql` contains sample users, helpers and bookings for local development. It is for LOCAL use only, never CI or production. Load it once on a fresh database, after the API or the tests have started at least once (so Flyway has created the tables):

```powershell
Get-Content database-design\dev-seed-data.sql | docker compose exec -T db psql -U dosth -d dosth
```

Do not run it twice on the same database. The seed contains no admin credentials; you create those yourself in section 7.

## 7. Create your first admin (local)

An admin account belongs to an existing user row (the sample data contains user `10001`). Admin passwords are never stored in git or in seed files; you choose one in a hidden prompt.

Build the jar, then run the provisioning runner in a real PowerShell window (it needs a real console for the password prompt):

```powershell
.\mvnw.cmd -B -DskipTests package
java -jar target\dosth-backend-0.0.1-SNAPSHOT.jar --spring.main.web-application-type=none --admin.provision.enabled=true --user-id=10001
```

Follow the prompts and remember the username and password you chose (passwords must be 8–72 characters with at least one uppercase letter, one lowercase letter, one digit, one special character, no spaces, and must not contain the username). Passwords are always entered at the masked console prompt, never as CLI arguments. The first admin of a fresh deployment is created with this terminal runner; once signed in, create additional admins from the admin panel (`POST /api/v1/admin/admins`, see [docs/ADMIN_MANAGEMENT_API.md](ADMIN_MANAGEMENT_API.md)). The database must be running and your secrets must be loaded.

> **Deployment / migration note:** Deploy the backend first so Flyway migration `V16` runs; existing admins keep working unchanged (`must_change_password = false`, `token_version = 0`), and new admins will be created from the admin panel.

## 8. Try the admin login

Admin login has two steps: username + password, then a 6-digit code from an authenticator app (Google Authenticator or Microsoft Authenticator). A brand-new admin must first enroll the authenticator once.

### 8.1 First-time authenticator enrollment

Replace `<username>` with your admin username. The challenge from the login step is valid for 10 minutes.

```powershell
$base = 'http://localhost:8080/api/v1/admin/auth'
$sec  = Read-Host 'Admin password' -AsSecureString
$pw   = [System.Net.NetworkCredential]::new('', $sec).Password

$login = Invoke-RestMethod -Method Post -Uri "$base/login" -ContentType 'application/json' -Body (@{username='<username>'; password=$pw} | ConvertTo-Json)
$login.nextStep                      # a new admin is told to enroll

$enroll = Invoke-RestMethod -Method Post -Uri "$base/totp/enroll" -ContentType 'application/json' -Body (@{challenge=$login.challenge} | ConvertTo-Json)
$enroll.secret                       # type this key into the authenticator app (Add account -> Enter a setup key)

$code = Read-Host 'Code from the authenticator app'
$done = Invoke-RestMethod -Method Post -Uri "$base/totp/enroll/verify" -ContentType 'application/json' -Body (@{challenge=$login.challenge; code=$code} | ConvertTo-Json)
$done.recoveryCodes                  # SAVE THESE NOW: 10 single-use codes, shown only once
$pw = $null
```

### 8.2 Normal login (after enrollment)

This is the flow you use every time, and it also checks token refresh and logout. It never prints tokens or your password.

```powershell
$base = 'http://localhost:8080/api/v1/admin/auth'
$sec  = Read-Host 'Admin password' -AsSecureString
$pw   = [System.Net.NetworkCredential]::new('', $sec).Password

# step 1: password
$login = Invoke-RestMethod -Method Post -Uri "$base/login" -ContentType 'application/json' -Body (@{username='<username>'; password=$pw} | ConvertTo-Json)
"nextStep: $($login.nextStep)"

# step 2: 6-digit code from the authenticator app
$code = Read-Host 'Authenticator code'
$tok  = Invoke-RestMethod -Method Post -Uri "$base/totp/verify" -ContentType 'application/json' -Body (@{challenge=$login.challenge; code=$code} | ConvertTo-Json)
"tokenType: $($tok.tokenType)  expiresIn: $($tok.expiresIn)"    # expect Bearer / 900

# refresh rotates the refresh token
$tok2 = Invoke-RestMethod -Method Post -Uri "$base/refresh" -ContentType 'application/json' -Body (@{refreshToken=$tok.refreshToken} | ConvertTo-Json)
"refresh OK: $([bool]$tok2.accessToken)"

# the OLD refresh token must now be rejected (401)
try {
  Invoke-RestMethod -Method Post -Uri "$base/refresh" -ContentType 'application/json' -Body (@{refreshToken=$tok.refreshToken} | ConvertTo-Json) | Out-Null
  "FAIL: old refresh token still works"
} catch { "old refresh reuse -> HTTP $($_.Exception.Response.StatusCode.value__)  (expect 401)" }

# logout revokes the refresh token
Invoke-RestMethod -Method Post -Uri "$base/logout" -ContentType 'application/json' -Body (@{refreshToken=$tok2.refreshToken} | ConvertTo-Json) | Out-Null
try {
  Invoke-RestMethod -Method Post -Uri "$base/refresh" -ContentType 'application/json' -Body (@{refreshToken=$tok2.refreshToken} | ConvertTo-Json) | Out-Null
  "FAIL: refresh works after logout"
} catch { "refresh after logout -> HTTP $($_.Exception.Response.StatusCode.value__)  (expect 401)" }
$pw = $null
```

A code can be used only once and expires every 30 seconds. If one is rejected, wait for the next code.

If you lose the authenticator, use one of your 10 recovery codes (`POST /api/v1/admin/auth/recovery/verify` with `{"challenge": "...", "recoveryCode": "..."}`); each recovery code works once.

### 8.3 Admin API reference

All endpoints are `POST` under `/api/v1/admin/auth`:

| Endpoint | Body | Returns |
| --- | --- | --- |
| `/login` | `username`, `password` | `challenge`, `nextStep`, `expiresInSeconds` |
| `/totp/enroll` | `challenge` | `secret`, `otpAuthUri`, `nextStep` |
| `/totp/enroll/verify` | `challenge`, `code` | `message`, `recoveryCodes` |
| `/totp/verify` | `challenge`, `code` | `accessToken`, `refreshToken`, `tokenType`, `expiresIn`, `mustChangePassword` |
| `/recovery/verify` | `challenge`, `recoveryCode` | tokens (as above) |
| `/refresh` | `refreshToken` | new tokens (old refresh token is revoked) |
| `/logout` | `refreshToken` | confirmation message |
| `/change-password` *(authenticated `Bearer`)* | `username`, `currentPassword`, `newPassword`, `totpCode` | fresh tokens (`mustChangePassword: false`; bumps `token_version`, revokes prior refresh tokens); failed re-auth returns HTTP `400` (`INVALID_CREDENTIALS`), rate-limited to `429` (`Retry-After`) |

`GET /api/v1/admin/auth/me` (`Bearer <accessToken>`) returns admin profile fields including `mustChangePassword` (while `role` remains `"ADMIN"`).

Everything under `/api/v1/admin/**` other than the public auth endpoints requires `Authorization: Bearer <accessToken>` and the `ADMIN` role. Active admin tokens are re-checked per request: suspended/deactivated/deleted admins receive HTTP `401` (`ACCOUNT_INACTIVE`), revoked sessions (mismatched `tv` claim) receive HTTP `401` (`TOKEN_REVOKED`), and admins with `mustChangePassword = true` receive HTTP `403` (`PASSWORD_CHANGE_REQUIRED`) on all routes except `GET /api/v1/admin/auth/me`, `POST /api/v1/admin/auth/change-password`, and `POST /api/v1/admin/auth/logout`.

Limits: at most 5 login or `/change-password` attempts per user/username and 20 per IP address in every 15 minutes (the 6th returns HTTP 429 with a `Retry-After` header). If Redis is down, both return 503 instead of letting attempts through.

## 9. Automated smoke test (local only)

`scripts/admin-auth-smoke-test.ps1` runs the whole admin flow against your running API in 12 steps (wrong password, enrollment, TOTP, tokens, refresh reuse, logout, recovery codes, TOTP replay, rate limit) and prints `PASS` or `FAIL` for each. It generates the authenticator codes itself, so it works on an admin that has NOT enrolled an authenticator yet (reset one first with section 10.1 if needed):

```powershell
.\scripts\admin-auth-smoke-test.ps1 -Username <username> -ResetLimiter
```

`-ResetLimiter` is required for the full run: it clears the login limiter keys in Redis between steps so the 5-attempts limit does not stop the run early. The script only talks to localhost and asks for the admin password in a hidden prompt. Never run it against a shared or production server.

## 10. Local resets (development only, never production)

### 10.1 Reset one admin's authenticator

Use this to enroll again (for example to re-run the smoke test). The password stays the same; the old authenticator entry and recovery codes stop working.

```powershell
docker compose exec -T db psql -U dosth -d dosth -c "UPDATE admin_credentials SET totp_enabled=false, totp_secret_encrypted=NULL, last_totp_step=NULL WHERE username='<username>'; DELETE FROM admin_recovery_codes WHERE admin_credential_id=(SELECT id FROM admin_credentials WHERE username='<username>');"
```

### 10.2 Clear the login rate limiter

If you see HTTP 429 and do not want to wait up to 15 minutes:

```powershell
docker compose exec -T redis redis-cli --scan --pattern "admin-login:*" | ForEach-Object { docker compose exec -T redis redis-cli del $_ }
```

### 10.3 Stop, restart and wipe

```powershell
docker compose stop            # stop containers, keep data
docker compose up -d           # start them again
docker compose down            # remove containers, keep database data
docker compose down -v         # remove containers AND all local data (you must redo sections 6 and 7)
```

## 11. Troubleshooting

- **Secrets empty, or the api container exits right after starting** - you are in a window opened before the setup script ran. Open a NEW PowerShell window, check section 3, then `docker compose up -d --build api`.
- **`curl: (52) Empty reply from server` right after starting** - the API is still booting. Wait 30 seconds and retry; if it persists, run `docker compose logs --tail 40 api`.
- **"docker compose" unknown command, or access denied on `.docker\config.json`** - run the command in your own PowerShell (not inside an IDE assistant's shell) with Docker Desktop running.
- **Login returns 503** - Redis is not running (the limiter fails closed): `docker compose up -d redis`.
- **Login returns 429** - rate limit reached on failed attempts for that username+IP pair or IP; wait up to 15 minutes or clear the keys (section 10.2). A successful login clears its failed-attempt counter.
- **CORS blocked in browser / Proxy IP headers** - under non-prod profiles (`!prod & !production`), `dosth.cors.allowed-origins` (`DOSTH_CORS_ALLOWED_ORIGINS`) defaults to `http://localhost:5173,http://localhost:5174,http://localhost:3000,http://localhost:8081` (must be set explicitly in prod). `server.forward-headers-strategy` (`SERVER_FORWARD_HEADERS_STRATEGY`) defaults to `none` so `X-Forwarded-For` is ignored unless deployed behind a trusted reverse proxy (`framework` / `native`).
- **Port already in use (8080, 5432, 6379, 5672)** - stop the other program using it, or stop a leftover stack with `docker compose down`.
- **Tests fail with "connection refused"** - start db, redis and rabbitmq first: `docker compose up -d db redis rabbitmq`.
- **Authenticator code rejected** - the code was already used or has expired (30 seconds); wait for the next one and make sure your phone's clock is set to automatic.
- **Admin's authenticator can no longer be verified after you changed `ADMIN_TOTP_ENCRYPTION_KEY` or moved to a new machine** - the stored secret cannot be decrypted with the new key; reset that admin's authenticator (section 10.1) and enroll again.
- **Git says "LF will be replaced by CRLF"** - harmless Windows line-ending warning.

## 12. Rules for contributing

- Never commit secrets, passwords, tokens, recovery codes or a `.env` file.
- Do not use `git add .` blindly; check `git status` first so build output (`target/`) and local notes are not committed.
- CI creates its own throwaway secrets on every run (you do not configure anything in GitHub for the tests), and it runs the same `mvnw clean verify` as section 5.
- Run the tests (section 5) before pushing and open a pull request to `main` from your `feat/...` branch.

## 13. Customer and Helper accounts (username + password)

You can register and log in as a Customer or Helper locally using PowerShell `Invoke-RestMethod`.

### 13.1 Customer registration and login

```powershell
# 1. Register a new Customer account
$registerBody = @{
    username = "local_customer_1"
    name     = "Local Customer"
    phone    = "9876543210"
    email    = "customer1@example.com"
    password = "Test@Password123"
} | ConvertTo-Json

Invoke-RestMethod -Method Post `
    -Uri "http://localhost:8080/api/v1/auth/customer/register" `
    -ContentType "application/json" `
    -Body $registerBody

# 2. Log in with the Customer account (tokens stored in variable, never printed)
$loginBody = @{
    username = "local_customer_1"
    password = "Test@Password123"
} | ConvertTo-Json

$auth = Invoke-RestMethod -Method Post `
    -Uri "http://localhost:8080/api/v1/auth/customer/login" `
    -ContentType "application/json" `
    -Body $loginBody

# 3. Access /me endpoint with Bearer access token
$headers = @{ Authorization = "Bearer $($auth.accessToken)" }
Invoke-RestMethod -Method Get `
    -Uri "http://localhost:8080/api/v1/auth/me" `
    -Headers $headers
```

### 13.2 Helper registration and login

```powershell
# 1. Register a new Helper account (approval_status will be PENDING_APPROVAL)
$helperRegisterBody = @{
    username = "local_helper_1"
    name     = "Local Helper"
    phone    = "9876543211"
    password = "Test@Password123"
} | ConvertTo-Json

Invoke-RestMethod -Method Post `
    -Uri "http://localhost:8080/api/v1/auth/helper/register" `
    -ContentType "application/json" `
    -Body $helperRegisterBody

# 2. Log in with the Helper account
$helperLoginBody = @{
    username = "local_helper_1"
    password = "Test@Password123"
} | ConvertTo-Json

$helperAuth = Invoke-RestMethod -Method Post `
    -Uri "http://localhost:8080/api/v1/auth/helper/login" `
    -ContentType "application/json" `
    -Body $helperLoginBody
```

### 13.3 Troubleshooting Customer & Helper auth

- **409 Conflict (`USERNAME_TAKEN` or `PHONE_ALREADY_REGISTERED`)**: The username or phone number is already registered in the database. Choose a different username or phone, or connect to the database to inspect existing accounts.
- **429 Too Many Requests (`TOO_MANY_REQUESTS`)**: The login rate limiter has locked the username (5 attempts per 15 minutes) or IP address. Wait for the `Retry-After` seconds or clear the rate limiter keys in Redis:
  ```powershell
  docker compose exec -T redis redis-cli --scan --pattern "user-login:*" | ForEach-Object { docker compose exec -T redis redis-cli del $_ }
  ```
- **503 Service Unavailable (`REQUEST_FAILED`)**: Redis is not running or unreachable. The rate limiter operates in fail-closed mode: start Redis using `docker compose up -d redis`.

## 14. Payments (Mock Gateway & Webhook Testing)

The backend includes an end-to-end payment management system that defaults to a `mock` gateway in local and dev environments. It requires zero external accounts or credentials to test.

### 14.1 Configuration

In `application.yml`, payment defaults to:
- `payment.gateway.provider: mock`
- `payment.mock.webhook-secret: dosth_mock_webhook_secret_dev_only`

To use real Razorpay credentials later without code changes, configure:
```powershell
$env:PAYMENT_GATEWAY_PROVIDER = "razorpay"
$env:RAZORPAY_KEY_ID = "rzp_test_..."
$env:RAZORPAY_KEY_SECRET = "your_key_secret"
$env:RAZORPAY_WEBHOOK_SECRET = "your_webhook_secret"
```

### 14.2 End-to-end payment flow in PowerShell

With the backend running locally (`http://localhost:8080`), you can test the complete payment lifecycle:

```powershell
# 1. Customer initiates payment order for completed booking #1
$headers = @{
    "Authorization" = "Bearer $customerToken"
    "Content-Type"  = "application/json"
}
$orderResp = Invoke-RestMethod -Method Post `
    -Uri "http://localhost:8080/api/v1/payments/order" `
    -Headers $headers `
    -Body '{"bookingId": 1}'

$orderId = $orderResp.gatewayOrderId
$paymentId = $orderResp.paymentId
$amountPaise = $orderResp.amountPaise

# 2. Simulate payment capture webhook using helper script
.\scripts\simulate-payment-webhook.ps1 `
    -OrderId $orderId `
    -PaymentId "pay_mock_$([Guid]::NewGuid().ToString('N').Substring(0,10))" `
    -AmountPaise $amountPaise `
    -Replay

# 3. Customer verifies payment status
$verifyResp = Invoke-RestMethod -Method Post `
    -Uri "http://localhost:8080/api/v1/payments/verify?paymentId=$paymentId" `
    -Headers $headers

# 4. Helper inspects earnings & ledger
$helperHeaders = @{ "Authorization" = "Bearer $helperToken" }
$earnings = Invoke-RestMethod -Method Get `
    -Uri "http://localhost:8080/api/v1/helpers/me/earnings" `
    -Headers $helperHeaders

# 5. Admin views payment & audit breakdown
$adminHeaders = @{ "Authorization" = "Bearer $adminToken" }
$adminPayment = Invoke-RestMethod -Method Get `
    -Uri "http://localhost:8080/api/v1/admin/payments?bookingId=1" `
    -Headers $adminHeaders
```

## 15. Admin Dashboard, Profile & Catalog API Smoke Test (PowerShell)

With an admin access token obtained via section 8 (`$adminToken`), you can smoke-test the 7 admin endpoints:

```powershell
$adminHeaders = @{ "Authorization" = "Bearer $adminToken" }

# 1. Dashboard (D1)
Invoke-RestMethod -Method Get -Uri "http://localhost:8080/api/v1/admin/dashboard" -Headers $adminHeaders

# 2. Admin Profile (P1)
Invoke-RestMethod -Method Get -Uri "http://localhost:8080/api/v1/admin/auth/me" -Headers $adminHeaders

# 3. List Categories (C1)
$categories = Invoke-RestMethod -Method Get -Uri "http://localhost:8080/api/v1/admin/categories?page=0&size=10" -Headers $adminHeaders

# 4. Create Category (C2)
$newCat = Invoke-RestMethod -Method Post -Uri "http://localhost:8080/api/v1/admin/categories" `
    -Headers $adminHeaders -ContentType "application/json" `
    -Body '{"name":"Deep Cleaning","description":"Intensive residential sanitization"}'

# 5. Update Category (C3)
Invoke-RestMethod -Method Patch -Uri "http://localhost:8080/api/v1/admin/categories/$($newCat.id)" `
    -Headers $adminHeaders -ContentType "application/json" `
    -Body '{"description":"Intensive residential and commercial sanitization"}'

# 6. Publish Rate (C5)
Invoke-RestMethod -Method Post -Uri "http://localhost:8080/api/v1/admin/categories/$($newCat.id)/rates" `
    -Headers $adminHeaders -ContentType "application/json" `
    -Body '{"hourlyRate":350.00,"minimumHours":1.5,"commissionPercent":15.00}'

# 7. Get Rate History (C4)
Invoke-RestMethod -Method Get -Uri "http://localhost:8080/api/v1/admin/categories/$($newCat.id)/rates" -Headers $adminHeaders
```

## 16. Admin Bookings, Disputes, Reports & Audit Logs Smoke Test (PowerShell)

With an admin access token obtained via section 8 (`$adminToken`), you can smoke-test the remaining Admin Panel endpoints (API086, API087, API088, API089, API090, API092, API093).

### Step 1: Seed a Test Booking and Dispute (Optional / Dev DB)
If testing in an environment where no bookings or disputes exist yet, you can seed one test booking and dispute outside the repository in `$env:TEMP`:

```powershell
$seedSql = @"
DO `$\$
DECLARE
    v_cust_id BIGINT;
    v_cat_id BIGINT;
    v_book_id BIGINT;
BEGIN
    SELECT id INTO v_cust_id FROM users WHERE role = 'CUSTOMER' LIMIT 1;
    SELECT id INTO v_cat_id FROM categories WHERE is_active = true LIMIT 1;
    IF v_cust_id IS NOT NULL AND v_cat_id IS NOT NULL THEN
        INSERT INTO bookings (customer_id, category_id, status, city, pickup_address, pickup_lat, pickup_lon)
        VALUES (v_cust_id, v_cat_id, 'DISPUTED', 'Bengaluru', 'Dev Address 1', 12.9716, 77.5946)
        RETURNING id INTO v_book_id;

        INSERT INTO disputes (booking_id, raised_by, reason, status)
        VALUES (v_book_id, v_cust_id, 'Helper arrived late and did not complete tasks', 'OPEN');
    END IF;
END `$\$;
"@

$seedFile = Join-Path $env:TEMP "seed_admin_smoke.sql"
Set-Content -LiteralPath $seedFile -Value $seedSql -Encoding UTF8
Get-Content -LiteralPath $seedFile | docker compose exec -T db psql -U postgres -d dosth
Remove-Item -LiteralPath $seedFile -Force
```

### Step 2: Smoke-Test the Endpoints

```powershell
$adminHeaders = @{ "Authorization" = "Bearer $adminToken" }

# 1. List Bookings (API086)
$bookings = Invoke-RestMethod -Method Get -Uri "http://localhost:8080/api/v1/admin/bookings?page=0&size=5" -Headers $adminHeaders

# 2. Get Booking Detail (API087)
$bookingId = $bookings.content[0].id
Invoke-RestMethod -Method Get -Uri "http://localhost:8080/api/v1/admin/bookings/$bookingId" -Headers $adminHeaders

# 3. List Dispute Queue with Status Counts (API088)
$disputes = Invoke-RestMethod -Method Get -Uri "http://localhost:8080/api/v1/admin/disputes?status=OPEN" -Headers $adminHeaders

# 4. Get Dispute Detail & Evidence Pack (API089)
$disputeId = $disputes.content[0].id
Invoke-RestMethod -Method Get -Uri "http://localhost:8080/api/v1/admin/disputes/$disputeId" -Headers $adminHeaders

# 5. Resolve Dispute (API090)
$resolveBody = @{
    status = "RESOLVED"
    outcome = "Admin investigated evidence and resolved the matter with customer confirmation."
    expectedStatus = "OPEN"
} | ConvertTo-Json

Invoke-RestMethod -Method Patch -Uri "http://localhost:8080/api/v1/admin/disputes/$disputeId" `
    -Headers $adminHeaders -ContentType "application/json" -Body $resolveBody

# 6. Generate Business Reports (API092)
# Revenue Summary (JSON)
Invoke-RestMethod -Method Get -Uri "http://localhost:8080/api/v1/admin/reports?type=REVENUE_SUMMARY&groupBy=day" -Headers $adminHeaders
# Bookings Summary (JSON)
Invoke-RestMethod -Method Get -Uri "http://localhost:8080/api/v1/admin/reports?type=BOOKINGS_SUMMARY&groupBy=day" -Headers $adminHeaders
# Revenue Summary (CSV)
Invoke-RestMethod -Method Get -Uri "http://localhost:8080/api/v1/admin/reports?type=REVENUE_SUMMARY&format=csv" -Headers $adminHeaders

# 7. Query Redacted Audit Logs (API093)
Invoke-RestMethod -Method Get -Uri "http://localhost:8080/api/v1/admin/audit-logs?page=0&size=10" -Headers $adminHeaders
```


