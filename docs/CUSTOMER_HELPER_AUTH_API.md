# Customer & Helper Authentication API Specification

This document details the username and password authentication APIs for Customers and Helpers in the DOSTH Backend.

---

## 1. Overview and Architecture

The authentication subsystem provides separate registration and login flows for Customers and Helpers, unified session management (refresh and logout), and identity inspection (`/me`).

### Key Principles
- **Credential Storage**: Passwords are encrypted using BCrypt (work factor 12) with random salting. Passwords are never stored, logged, or returned in plain text.
- **Two-Step Onboarding**: Registration returns a `201 Created` user summary without authentication tokens. Users must explicitly log in to receive access and refresh tokens.
- **JWT Access Tokens**: Signed using HMAC-SHA256 (`HS256`). Access tokens carry audience `dosth-app`, subject (`userId`), and role claims (`CUSTOMER` or `HELPER`), with a 15-minute expiration (900 seconds).
- **Refresh Token Rotation**: Refresh tokens are cryptographically random 256-bit URL-safe tokens stored as SHA-256 digests with a 7-day lifetime. Every refresh request rotates the token pair and revokes the previous refresh token.
- **Uniform Error Handling**: Login failures return uniform HTTP 401 responses and a dummy password comparison is performed for unknown usernames to reduce timing differences and prevent account enumeration.

---

## 2. Endpoints Summary

| Method | Endpoint | Auth Required | Description |
|---|---|---|---|
| `POST` | `/api/v1/auth/customer/register` | None (Public) | Registers a new Customer account |
| `POST` | `/api/v1/auth/customer/login` | None (Public) | Authenticates a Customer, returns tokens |
| `POST` | `/api/v1/auth/helper/register` | None (Public) | Registers a new Helper account (`PENDING_APPROVAL`) |
| `POST` | `/api/v1/auth/helper/login` | None (Public) | Authenticates a Helper, returns tokens |
| `POST` | `/api/v1/auth/refresh` | None (Public) | Rotates refresh token and issues new token pair |
| `POST` | `/api/v1/auth/logout` | None (Public) | Revokes active refresh token |
| `GET` | `/api/v1/auth/me` | Bearer (Customer / Helper) | Returns current authenticated user summary |

---

## 3. Request and Response Examples

### 3.1 Customer Registration
**`POST /api/v1/auth/customer/register`**

**Request:**
```json
{
  "username": "alice_customer",
  "name": "Alice Smith",
  "phone": "9876543210",
  "email": "alice.smith@example.com",
  "password": "Password@123"
}
```

**Response (`201 Created`):**
```json
{
  "userId": 1001,
  "username": "alice_customer",
  "role": "CUSTOMER",
  "name": "Alice Smith",
  "phone": "+919876543210",
  "email": "alice.smith@example.com"
}
```

---

### 3.2 Customer Login
**`POST /api/v1/auth/customer/login`**

**Request:**
```json
{
  "username": "alice_customer",
  "password": "Password@123"
}
```

**Response (`200 OK`):**
```json
{
  "accessToken": "eyJhbGciOiJIUzI1NiIsInR5cCI6IkpXVCJ9...",
  "refreshToken": "x8YhVp8y_7m8K...",
  "tokenType": "Bearer",
  "expiresIn": 900,
  "user": {
    "userId": 1001,
    "username": "alice_customer",
    "role": "CUSTOMER",
    "name": "Alice Smith",
    "phone": "+919876543210",
    "email": "alice.smith@example.com"
  }
}
```

---

### 3.3 Helper Registration
**`POST /api/v1/auth/helper/register`**

**Request:**
```json
{
  "username": "bob_plumber",
  "name": "Bob Builder",
  "phone": "9876543211",
  "password": "Password@123"
}
```

**Response (`201 Created`):**
```json
{
  "userId": 2001,
  "username": "bob_plumber",
  "role": "HELPER",
  "name": "Bob Builder",
  "phone": "+919876543211",
  "approvalStatus": "PENDING_APPROVAL"
}
```

---

### 3.4 Helper Login
**`POST /api/v1/auth/helper/login`**

**Request:**
```json
{
  "username": "bob_plumber",
  "password": "Password@123"
}
```

**Response (`200 OK`):**
```json
{
  "accessToken": "eyJhbGciOiJIUzI1NiIsInR5cCI6IkpXVCJ9...",
  "refreshToken": "kL9mZq...",
  "tokenType": "Bearer",
  "expiresIn": 900,
  "user": {
    "userId": 2001,
    "username": "bob_plumber",
    "role": "HELPER",
    "name": "Bob Builder",
    "phone": "+919876543211",
    "approvalStatus": "PENDING_APPROVAL"
  }
}
```

---

### 3.5 Token Refresh (Rotation)
**`POST /api/v1/auth/refresh`**

**Request:**
```json
{
  "refreshToken": "kL9mZq..."
}
```

**Response (`200 OK`):**
```json
{
  "accessToken": "eyJhbGciOiJIUzI1NiIsInR5cCI6IkpXVCJ9...",
  "refreshToken": "new_mZq71...",
  "tokenType": "Bearer",
  "expiresIn": 900,
  "user": {
    "userId": 2001,
    "username": "bob_plumber",
    "role": "HELPER",
    "name": "Bob Builder",
    "phone": "+919876543211",
    "approvalStatus": "PENDING_APPROVAL"
  }
}
```

---

### 3.6 Logout
**`POST /api/v1/auth/logout`**

**Request:**
```json
{
  "refreshToken": "new_mZq71..."
}
```

**Response (`204 No Content`):** Empty body.

---

### 3.7 Current User Profile (`/me`)
**`GET /api/v1/auth/me`**

**Headers:**
`Authorization: Bearer <accessToken>`

**Response (`200 OK`):**
```json
{
  "userId": 2001,
  "username": "bob_plumber",
  "role": "HELPER",
  "name": "Bob Builder",
  "phone": "+919876543211",
  "approvalStatus": "PENDING_APPROVAL"
}
```

---

## 4. Helper Service Category and KYC

Registration only creates the Helper account in `PENDING_APPROVAL` status. The Helper's service category (for example plumber, electrician) and identity verification documents are intentionally **NOT** collected during registration.

Instead, service categories and verification documents are collected after login by the KYC form, built by another developer, which populates `helper_categories` and `kyc_documents`.

The mobile Helper application should redirect the Helper to the KYC submission screen after the first login whenever `approvalStatus` is `PENDING_APPROVAL`. The KYC service identifies the helper by the `userId` in the JWT access token subject (`sub` claim) or from `GET /api/v1/auth/me`.

---

## 5. Input Validation Rules

### Username
- **Length**: 4 to 30 characters.
- **Pattern**: Must start with a letter and contain only ASCII letters, digits, underscores (`_`), or dots (`.`). Regex: `^[A-Za-z][A-Za-z0-9_.]{3,29}$`.
- **Normalization**: Trimmed and converted to lowercase.

### Name
- **Length**: 2 to 150 characters.
- **Pattern**: Letters, spaces, hyphens, dots, and apostrophes. Regex: `^[\p{L}][\p{L} .'-]{1,149}$`.
- **Normalization**: Multiple consecutive spaces are collapsed to a single space.

### Phone Number
- **Format**: E.164 international format (`+` followed by 8 to 15 digits, first digit `1`-`9`: `^\+[1-9][0-9]{7,14}$`).
- **Indian Numbers**: 10-digit numbers starting with `6`, `7`, `8`, or `9` (with spaces or hyphens stripped) are automatically normalized with prefix `+91` (stored as `+91XXXXXXXXXX`).
- **Admin Customer Edit (`PATCH /api/v1/admin/customers/{id}`)**: Applies the same normalization and validation rule via `AuthInputNormalizer.normalizePhone` whenever `phone` is provided. Invalid formats (such as 9 digits, 11 bare digits, leading digits `0`-`5`, letters, or symbols) return HTTP `400` (`VALIDATION_ERROR`, `"Request validation failed"`) with `fieldErrors: [{ "field": "phone", "message": "Invalid phone number format" }]`. Duplicate normalized phones return `409 Conflict`.

### Email (Customer only)
- **Length**: Maximum 254 characters.
- **Pattern**: Valid email syntax. Regex: `^[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\.[A-Za-z]{2,}$`.
- **Normalization**: Trimmed and converted to lowercase (blank values normalize to `NULL`).
- **Uniqueness**: Customer emails are unique case-insensitively across non-empty `customer_profiles.email` values (`uq_customer_profiles_email_lower`). Duplicate emails on `POST /api/v1/auth/customer/register` or `PATCH /api/v1/admin/customers/{id}` return `409 EMAIL_ALREADY_REGISTERED`. Accounts without an email (`NULL` or blank) remain allowed.

### Password Policy
- **Length**: 8 to 72 bytes (UTF-8).
- **Complexity**: Must contain at least one uppercase letter, one lowercase letter, one digit, and one special character, with no spaces. Regex: `^(?=.*[a-z])(?=.*[A-Z])(?=.*[0-9])(?=.*[^A-Za-z0-9\s])\S{8,72}$`.
- **Content Restriction**: Must not contain the normalized username (case-insensitive check).

---

## 6. Error Handling and Status Codes

All errors adhere to the standard `ApiError` format:

```json
{
  "timestamp": "2026-11-16T10:00:00Z",
  "status": 400,
  "code": "VALIDATION_ERROR",
  "message": "Request validation failed",
  "path": "/api/v1/auth/customer/register",
  "fieldErrors": [
    {
      "field": "phone",
      "message": "Invalid phone number format"
    }
  ]
}
```

### Error Code Reference

| Status | Code | Message / Cause |
|---|---|---|
| `400` | `VALIDATION_ERROR` | Request body failed Jakarta validation or normalizer checks. Includes `fieldErrors`. |
| `400` | `MALFORMED_REQUEST` | Request body is empty, invalid JSON, or missing required structure. |
| `401` | `AUTHENTICATION_FAILED` | Invalid username, wrong password, role mismatch, or inactive token. Message is always `"Invalid username or password"`. |
| `403` | `ACCOUNT_NOT_ACTIVE` | The user account status in `users` table is not `ACTIVE` (e.g., `SUSPENDED` or `DEACTIVATED`). |
| `403` | `HELPER_ACCOUNT_BLOCKED` | Helper profile `approval_status` is `SUSPENDED`. |
| `409` | `USERNAME_TAKEN` | The chosen username is already taken by another customer, helper, or admin. |
| `409` | `PHONE_ALREADY_REGISTERED` | The normalized phone number already exists in the `users` table. |
| `409` | `EMAIL_ALREADY_REGISTERED` | The normalized email address is already registered to another customer account (on `POST /api/v1/auth/customer/register` or `PATCH /api/v1/admin/customers/{id}`). |
| `429` | `TOO_MANY_REQUESTS` | Rate limit exceeded. Contains `Retry-After` header indicating seconds to wait. |
| `503` | `REQUEST_FAILED` | Redis service is unavailable for rate limiting checks (fail-closed protection). |

---

## 7. Account and Approval Rules

- **Customer Login**: Allowed when `users.status = 'ACTIVE'`.
- **Helper Login & Refresh**:
  - `PENDING_APPROVAL`: Permitted to log in and refresh tokens (`approvalStatus: "PENDING_APPROVAL"`). The application directs the helper to KYC onboarding; operational endpoints (going online, location updates, dispatch offers) remain blocked.
  - `REJECTED`: Permitted to log in, refresh tokens, call `/api/v1/auth/me`, `/api/v1/auth/logout`, and KYC resubmission endpoints (`/api/v1/helpers/me/kyc/**`) (`approvalStatus: "REJECTED"`). All operational endpoints remain blocked by database status (`helper_profiles.approval_status <> 'APPROVED'`).
  - `APPROVED`: Permitted to log in and refresh tokens for full operations (`approvalStatus: "APPROVED"`).
  - `SUSPENDED`: Login blocked with `403 HELPER_ACCOUNT_BLOCKED`; refresh blocked with `401 Unauthorized`.
  - Any `users.status` other than `ACTIVE` (`SUSPENDED`, `DEACTIVATED`): Login blocked with `403 ACCOUNT_NOT_ACTIVE`; refresh blocked with `401 Unauthorized`.

---

## 8. Token Details

- **Audience (`aud`)**: `dosth-app` for Customer/Helper tokens; admin tokens carry `dosth-admin`. The decoder accepts both audiences; access is separated by role: `/api/v1/auth/me` requires ROLE_CUSTOMER or ROLE_HELPER, and `/api/v1/admin/**` requires ROLE_ADMIN.
- **Access Token Expiration**: 900 seconds (15 minutes).
- **Refresh Token Expiration**: 604,800 seconds (7 days).
- **Storage**: The server stores only the SHA-256 hex digest of refresh tokens in `refresh_tokens`.
- **Rotation**: Successful refresh revokes the presented refresh token and issues a new access/refresh pair.
- **Admin Isolation**: Admin refresh tokens presented to `/api/v1/auth/refresh` return `401 Unauthorized` and are **not** revoked, keeping the admin session intact.

---

## 9. Rate Limiting Rules

Login endpoints enforce brute-force protection backed by Redis:
- **Per Username & IP Pair**: Maximum 5 failed attempts per `sha256(normalizedUsername + "\n" + clientIp)` per 15-minute (900s) fixed window (prevents a single remote attacker from locking out a user for other IPs).
- **Per Client IP**: Maximum 100 failed attempts per client IP per 15-minute fixed window.
- **Key Names & Atomic Counting**: Redis keys are prefixed with `user-login:user:<sha256(username + "\n" + clientIp)>` and `user-login:ip:<ip>`. Counters and expiry are updated atomically, and a successful login clears the pair's user-scoped counter and decrements the IP counter so repeated valid logins do not accumulate toward lockout.
- **Response**: When limits are exceeded, returns HTTP `429 Too Many Requests` with a `Retry-After: <seconds>` header.
- **Fail-Closed**: If Redis is unreachable, login requests return HTTP `503 Service Unavailable`.

---

## 10. Security Notes

1. **Uniform Authentication Responses**: To prevent username enumeration, responses for unknown usernames, incorrect passwords, and wrong endpoint roles return identical `401 Unauthorized` status codes and messages.
2. **Timing Mitigation**: Unknown usernames perform a simulated BCrypt calculation against a pre-computed salt hash to equalize execution timing.
3. **No Tokens at Registration**: Registration endpoints return `201 Created` with profile information only. Tokens are only issued upon explicit authentication.
4. **Phone / OTP Readiness**: The phone/OTP columns in `users` are intentionally kept for a possible later phone+OTP login. Credentials live in the separate `user_credentials` table.

---

## 11. Notes for Mobile Team

- **Field Naming**: All JSON fields use standard `camelCase` (e.g. `userId`, `approvalStatus`, `refreshToken`).
- **Trim Inputs**: Always trim leading and trailing whitespace before sending usernames, names, or emails.
- **Token Security**: Store the `refreshToken` in secure hardware-backed storage (iOS Keychain, Android EncryptedSharedPreferences).
- **Validation Errors**: Check the `fieldErrors` array on `400 VALIDATION_ERROR` responses to map errors to form input fields.
- **KYC Onboarding & Resubmission**: Both `UserAuthResponse.user.approvalStatus` (returned by `/login` and `/refresh`) and `GET /api/v1/auth/me` expose `approvalStatus` (`PENDING_APPROVAL`, `REJECTED`, `APPROVED`, or `SUSPENDED` if queried prior to expiry). When `approvalStatus` is `PENDING_APPROVAL` or `REJECTED`, guide the helper to the KYC submission/correction screen (`/api/v1/helpers/me/kyc`). Do not cache `approvalStatus` from a JWT claim — fetch live state from login/refresh/`/me`.

---

## 12. Open Points for Mobile Team Confirmation

1. Confirm the JSON field names with the mobile team before merge: `username`, `name`, `phone`, `email`, `password`.

---

## 13. Customer Saved Addresses (`/api/v1/me/addresses`)

Authenticated Customers (`ACTIVE`) manage saved service addresses via:
- `GET /api/v1/me/addresses` — List saved addresses (default first, newest first)
- `POST /api/v1/me/addresses` — Create a saved address (`201 Created`)
- `PATCH /api/v1/me/addresses/{id}` — Update a saved address (`200 OK`)
- `DELETE /api/v1/me/addresses/{id}` — Delete a saved address (`204 No Content`)

### Request Fields (`POST` & `PATCH`)
- `label` (required, max 50): trimmed and uppercased (e.g. `HOME`, `WORK`).
- `addressLine1` (required, max 250): trimmed.
- `addressLine2`, `landmark` (optional, max 250 each): trimmed when provided.
- `city` (required, 2–100 chars): trimmed and internal whitespace collapsed to a single space. Must contain at least one Unicode letter and only letters (`\p{L}`), combining marks (`\p{M}`), spaces, dots (`.`), hyphens (`-`), or apostrophes (`'`): `^(?=.*\p{L})[\p{L}\p{M} .'-]{2,100}$`.
- `postalCode` (required): trimmed and all whitespace removed (for example `"560 001"` is stored as `"560001"`). Must pass Indian civilian PIN format rules:
  - 6 ASCII digits starting with `1`–`8` (`0` is invalid; `9` is reserved for the Army Postal Service / Field Post Offices)
  - No six identical digits (e.g. `111111`, `222222`, ..., `888888`)
  - No ascending or descending consecutive six-digit runs (e.g. `123456`, `234567`, `654321`, `543210`)
  - Note: this validates the PIN format only, not whether the PIN is actually assigned to a post office. Invalid values return `400 VALIDATION_ERROR` with `fieldErrors` entry `postalCode`: `"Invalid 6-digit Indian postal code"`.
- `latitude` (required, `-90.0` to `90.0`) & `longitude` (required, `-180.0` to `180.0`).
- `isDefault` (optional boolean), `bookingInstructions` (optional, max 1000, trimmed).

### Validation Error Example (`400 Bad Request`)

```json
{
  "timestamp": "2026-12-09T12:00:00Z",
  "status": 400,
  "code": "VALIDATION_ERROR",
  "message": "Request validation failed",
  "path": "/api/v1/me/addresses",
  "fieldErrors": [
    {
      "field": "city",
      "message": "Invalid city name"
    },
    {
      "field": "postalCode",
      "message": "Invalid 6-digit Indian postal code"
    }
  ]
}
```

