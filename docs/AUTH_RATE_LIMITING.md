# Authentication Rate Limiting

This document describes the Redis-backed authentication and session rate-limiting system in `dosth-backend`.

## Overview

All auth and session rate limits run through `RedisRateLimiter` before database queries or row locks execute.
The limiter uses a single atomic Redis Lua script per check that:

1. **Checks all required buckets before incrementing any counter** (`GET` before `INCR`), so blocked requests against an already locked username/identifier never increment or poison shared IP buckets.
2. **Applies window expiry (`EXPIRE`) only when a key is created** (or missing a TTL), never resetting the countdown on subsequent attempts.
3. **Returns the positive remaining TTL (`>= 1` second)** in `Retry-After` alongside HTTP `429 Too Many Requests` and the standard `ApiError` JSON envelope (`code: "TOO_MANY_REQUESTS"`).
4. **Never stores raw identifiers or client IPs in Redis keys**: all key values are hashed with SHA-256.

---

## Endpoint Limits & Policies

| Surface | Endpoint(s) | Scope / Keys | Default Limit | Window | On Limit | Redis Outage Behavior |
|---|---|---|---|---|---|---|
| `admin-login` | `POST /api/v1/admin/auth/login` | `(normalizedUsername + IP)` and `IP` | `5` / user+IP, `20` / IP | `900s` | `429 TOO_MANY_REQUESTS` + `Retry-After`; resets user+IP & decrements IP on `200` | Fail-closed (`503 SERVICE_UNAVAILABLE`) |
| `admin-pwchange` | `POST /api/v1/admin/auth/change-password` | `(pwchange:<userId> + IP)` and `IP` | `5` / user+IP, `20` / IP | `900s` | `429 TOO_MANY_REQUESTS` + `Retry-After`; request-only `newPassword` validation runs before limiter | Fail-closed (`503 SERVICE_UNAVAILABLE`) |
| `admin-mfa` | `POST /api/v1/admin/auth/totp/enroll`, `/totp/enroll/verify`, `/totp/verify`, `/recovery/verify` | `IP` (plus per-challenge 5-attempt limit in DB) | `10` / IP | `900s` | `429 TOO_MANY_REQUESTS` + `Retry-After`; invalid MFA codes below limit keep returning `401` | Fail-closed (`503 SERVICE_UNAVAILABLE`) |
| `customer-login` | `POST /api/v1/auth/customer/login` | `(normalizedIdentifier + IP)` and `IP` | `5` / user+IP, `100` / IP | `900s` | `429 TOO_MANY_REQUESTS` + `Retry-After`; resets user+IP & decrements IP on `200` | Fail-closed (`503 SERVICE_UNAVAILABLE`) |
| `helper-login` | `POST /api/v1/auth/helper/login` | `(normalizedIdentifier + IP)` and `IP` | `5` / user+IP, `100` / IP | `900s` | `429 TOO_MANY_REQUESTS` + `Retry-After`; resets user+IP & decrements IP on `200` | Fail-closed (`503 SERVICE_UNAVAILABLE`) |
| `customer-register` | `POST /api/v1/auth/customer/register` | `IP` | `10` / IP | `3600s` | `429 TOO_MANY_REQUESTS` + `Retry-After` | Fail-open (logs `WARN`, allows request) |
| `helper-register` | `POST /api/v1/auth/helper/register` | `IP` | `10` / IP | `3600s` | `429 TOO_MANY_REQUESTS` + `Retry-After` | Fail-open (logs `WARN`, allows request) |
| `refresh` | `POST /api/v1/auth/refresh` | `IP` | `60` / IP | `900s` | `429 TOO_MANY_REQUESTS` + `Retry-After` | Fail-open (logs `WARN`, allows request) |

**Note:** Job-start OTP rate limiting (`HelperJobOtpGuard`) is separate and unaffected.

---

## Redis Key Patterns & Identifier Normalization

Every rate-limit counter lives under:

```text
dosth:auth-rl:<surface>:<kind>:<sha256>
```

- **User bucket** (`kind = user`): `dosth:auth-rl:<surface>:user:sha256(normalizedIdentifier + "\n" + clientIp)`
- **IP bucket** (`kind = ip`): `dosth:auth-rl:<surface>:ip:sha256(clientIp)`

Identifier normalization applies **only** to the rate-limiter key (not database auth lookups):
- Leading/trailing whitespace is trimmed and ASCII/Unicode letters are lowercased using `Locale.ROOT`.
- Phone-like inputs (`^[+]?[0-9\s()-]+$` with >= 6 digits) have spaces, hyphens, and parentheses removed, and 10-digit Indian numbers (`[6-9][0-9]{9}`) or `91[6-9][0-9]{9}` are normalized to `+91XXXXXXXXXX`.

---

## Configuration Properties & Environment Variables

| Property | Env Override | Default |
|---|---|---|
| `admin.login.window-seconds` | `ADMIN_LOGIN_WINDOW_SECONDS` (via Spring relaxed binding) | `900` |
| `admin.login.max-attempts-per-username` | — | `5` |
| `admin.login.max-attempts-per-ip` | — | `20` |
| `user-auth.login.window-seconds` | — | `900` |
| `user-auth.login.max-attempts-per-username` | — | `5` |
| `user-auth.login.max-attempts-per-ip` | — | `100` |
| `user-auth.login.customer.max-attempts-per-ip` | `USER_AUTH_CUSTOMER_MAX_ATTEMPTS_PER_IP` | `${user-auth.login.max-attempts-per-ip}` (`100`) |
| `user-auth.login.helper.max-attempts-per-ip` | `USER_AUTH_HELPER_MAX_ATTEMPTS_PER_IP` | `${user-auth.login.max-attempts-per-ip}` (`100`) |
| `auth.rate-limit.admin-pwchange.*` | — | Mirrors `admin.login.*` |
| `auth.rate-limit.register.window-seconds` | `AUTH_RATE_LIMIT_REGISTER_WINDOW_SECONDS` | `3600` |
| `auth.rate-limit.register.max-attempts-per-ip` | `AUTH_RATE_LIMIT_REGISTER_MAX_ATTEMPTS_PER_IP` | `10` |
| `auth.rate-limit.refresh.window-seconds` | `AUTH_RATE_LIMIT_REFRESH_WINDOW_SECONDS` | `900` |
| `auth.rate-limit.refresh.max-attempts-per-ip` | `AUTH_RATE_LIMIT_REFRESH_MAX_ATTEMPTS_PER_IP` | `60` |
| `auth.rate-limit.admin-mfa.window-seconds` | `AUTH_RATE_LIMIT_ADMIN_MFA_WINDOW_SECONDS` | `900` |
| `auth.rate-limit.admin-mfa.max-attempts-per-ip` | `AUTH_RATE_LIMIT_ADMIN_MFA_MAX_ATTEMPTS_PER_IP` | `10` |
| `server.forward-headers-strategy` | `SERVER_FORWARD_HEADERS_STRATEGY` | `none` |
| `server.tomcat.remoteip.internal-proxies` | `SERVER_TOMCAT_REMOTEIP_INTERNAL_PROXIES` | `""` (empty = no proxies trusted) |

---

## Reverse Proxy & Spoofing Protection (EC2 Nginx / AWS ALB)

`ClientIpResolver` reads `HttpServletRequest.getRemoteAddr()` directly and **never** parses `X-Forwarded-For`, `Forwarded`, or `X-Real-IP` headers itself.

### Default (`SERVER_FORWARD_HEADERS_STRATEGY=none`)
- Forwarded headers are ignored completely.
- `getRemoteAddr()` returns the direct TCP peer address. Spoofing `X-Forwarded-For` does **not** bypass per-IP or per-user rate limits.

### Behind Same-Host Nginx (e.g., EC2)
1. Configure Nginx to **overwrite** (not append) `X-Forwarded-For`:
   ```nginx
   proxy_set_header X-Forwarded-For $remote_addr;
   proxy_set_header X-Forwarded-Proto $scheme;
   ```
2. Enable Tomcat's `RemoteIpValve` (`native` mode) and restrict `internal-proxies` to the Nginx peer IP:
   - API directly on host (`127.0.0.1`):
     ```env
     SERVER_FORWARD_HEADERS_STRATEGY=native
     SERVER_TOMCAT_REMOTEIP_INTERNAL_PROXIES=127\.0\.0\.1|0:0:0:0:0:0:0:1|::1
     ```
   - API inside Docker behind host Nginx (proxy peer is the Docker bridge gateway, e.g. `172.17-31.x.x`):
     restrict `SERVER_TOMCAT_REMOTEIP_INTERNAL_PROXIES` to the Docker subnet/gateway IP and bind container port `8080` to `127.0.0.1` (`127.0.0.1:8080:8080`).

### Behind AWS ALB
- Ensure the EC2 security group accepts port `8080` **only** from the ALB security group.
- Set:
  ```env
  SERVER_FORWARD_HEADERS_STRATEGY=native
  SERVER_TOMCAT_REMOTEIP_INTERNAL_PROXIES=10\.\d{1,3}\.\d{1,3}\.\d{1,3}
  ```
  (match your VPC CIDR where ALB nodes reside).
- **Avoid `framework` strategy** (`ForwardedHeaderFilter`) unless your ingress strips/overwrites untrusted `X-Forwarded-For` headers, because `ForwardedHeaderFilter` has no trusted-proxy IP allowlist.

---

## Fail-Closed vs. Fail-Open Behavior

- **Fail-closed (`503 SERVICE_UNAVAILABLE`)**: Used for admin login, admin password change, admin MFA, customer login, and helper login. If Redis is unreachable or errors, credential verification is paused rather than allowing unbounded brute-force attempts.
- **Fail-open (logs `WARN`)**: Used for customer registration, helper registration, and `/api/v1/auth/refresh`. A Redis outage will not prevent genuine users from signing up or rotating active sessions.

---

## Expiry & Unlock Operations

- Keys automatically expire after their configured `window-seconds` (`900s` for login/refresh/MFA, `3600s` for registration).
- Successful logins on `admin-login`, `admin-pwchange`, `customer-login`, and `helper-login` immediately delete the caller's `(identifier + IP)` key and decrement the corresponding `IP` bucket by 1.
- Manual emergency clear (when connected to Redis):
  - Prefer deleting specific hash keys computed from `sha256(normalizedIdentifier + "\n" + clientIp)` or `sha256(clientIp)` rather than `FLUSHDB`.
  - To list or clear all auth rate-limit keys in an emergency: `redis-cli --scan --pattern 'dosth:auth-rl:*'`.
