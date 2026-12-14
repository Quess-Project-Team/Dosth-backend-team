# Admin Account Management API (`/api/v1/admin/admins`)

All endpoints under `/api/v1/admin/admins` require an active admin Bearer access token (`ROLE_ADMIN`) validated per request by `AdminSessionValidationFilter` (`ACCOUNT_INACTIVE`, `TOKEN_REVOKED`, `PASSWORD_CHANGE_REQUIRED`).

All active, non-deleted administrators are equal (`users.role = 'ADMIN'`); any active admin who has completed required password changes can manage other admin accounts. Deleted admins remain soft-deleted (`deleted_at` populated, `users.status = 'DEACTIVATED'`) so existing foreign-key references remain intact.

---

## Summary of Endpoints

| Method | Path | Purpose | Success | Audit Action |
|---|---|---|---|---|
| `POST` | `/api/v1/admin/admins` | Create a new admin with generated temp password | `201 Created` (`Cache-Control: no-store`) | `ADMIN_CREATED` |
| `GET` | `/api/v1/admin/admins` | Paginated admin directory | `200 OK` | — |
| `PATCH` | `/api/v1/admin/admins/{userId}/deactivate` | Deactivate an admin & revoke sessions | `200 OK` | `ADMIN_DEACTIVATED` |
| `PATCH` | `/api/v1/admin/admins/{userId}/reactivate` | Reactivate a deactivated (non-deleted) admin | `200 OK` | `ADMIN_REACTIVATED` |
| `DELETE` | `/api/v1/admin/admins/{userId}` | Soft-delete an admin & revoke sessions | `204 No Content` | `ADMIN_DELETED` |
| `POST` | `/api/v1/admin/admins/{userId}/reset-password` | Issue a new generated temporary password | `200 OK` (`Cache-Control: no-store`) | `ADMIN_TEMP_PASSWORD_RESET` |

---

## 1. Create Admin (`POST /api/v1/admin/admins`)

Creates a `users` row (`role = ADMIN`, `status = ACTIVE`, unique auto-generated `+0...` placeholder phone) and an `admin_credentials` row with a BCrypt (strength 12) hash of a generated 16-character temporary password (`must_change_password = true`, `totp_enabled = false`, `created_by = actorUserId`).

- The `username` is trimmed, lowercased, checked for `3..100` chars matching `^[a-z0-9._-]+$`, and must not match any non-deleted admin.
- The `temporaryPassword` uses unambiguous characters only (`0`, `O`, `o`, `1`, `l`, `I` excluded), meets the strict password policy, and appears **only once** in the `201` response (never logged, stored plaintext, or written to audit metadata).

### Request
```json
{
  "username": "new_ops_admin"
}
```

### Response (`201 Created`, `Cache-Control: no-store`)
```json
{
  "userId": 10042,
  "username": "new_ops_admin",
  "status": "ACTIVE",
  "mustChangePassword": true,
  "createdAt": "2026-12-14T11:30:00Z",
  "temporaryPassword": "<generated-16-char-password>"
}
```

---

## 2. List Admins (`GET /api/v1/admin/admins`)

Returns paginated admin accounts sorted by `createdAt` descending. Soft-deleted admins are excluded by default.

### Query Parameters
| Parameter | Type | Default | Description |
|---|---|---|---|
| `page` | integer | `0` | Zero-based page index (`>= 0`) |
| `size` | integer | `20` | Page size (`1..100`) |
| `status` | string | — | Optional filter: `ACTIVE` or `DEACTIVATED` |
| `q` | string | — | Optional case-insensitive substring search on `username` |
| `includeDeleted` | boolean | `false` | Set `true` to include soft-deleted admins |

### Response (`200 OK`)
```json
{
  "content": [
    {
      "userId": 10042,
      "username": "new_ops_admin",
      "status": "ACTIVE",
      "mustChangePassword": true,
      "totpEnabled": false,
      "createdAt": "2026-12-14T11:30:00Z",
      "createdBy": {
        "userId": 10001,
        "username": "initial_admin"
      },
      "deletedAt": null,
      "isCurrent": false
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
> Sensitive fields (`password_hash`, TOTP secrets, recovery codes, `token_version`) are never serialized. Note that the schema does not include `lastLoginAt`, so that field is omitted.

---

## 3. Deactivate Admin (`PATCH /api/v1/admin/admins/{userId}/deactivate`)

Sets `users.status = DEACTIVATED`, increments `token_version`, revokes all active refresh tokens, and deletes open MFA challenges for that admin. Existing access tokens immediately fail with `401 ACCOUNT_INACTIVE`.

---

## 4. Reactivate Admin (`PATCH /api/v1/admin/admins/{userId}/reactivate`)

Sets `users.status = ACTIVE` for a deactivated non-deleted admin, keeping credentials, TOTP enrollment, and `mustChangePassword` intact.

---

## 5. Soft-Delete Admin (`DELETE /api/v1/admin/admins/{userId}`)

Returns `204 No Content`. Sets `deleted_at = NOW()`, `deleted_by = actorUserId`, `users.status = DEACTIVATED`, increments `token_version`, revokes all active refresh tokens, and deletes open MFA challenges. No rows are physically deleted, and the username becomes reusable for new active admins via partial unique index `uq_admin_credentials_active_username`.

---

## 6. Reset Temporary Password (`POST /api/v1/admin/admins/{userId}/reset-password`)

Generates a new 16-character temporary password, sets `must_change_password = true`, increments `token_version` (existing sessions receive `401 TOKEN_REVOKED`), revokes all active refresh tokens, and deletes open MFA challenges. TOTP enrollment (`totpEnabled` and secret) and `password_changed_at` are left untouched (`password_changed_at` updates only when the admin completes `POST /api/v1/admin/auth/change-password`).

> Existing Redis login rate-limit keys use one-way SHA-256 hashes incorporating client IP (`admin-login:user:<sha256>`), so prior IP-scoped login lockout keys are not cleared on reset.

### Response (`200 OK`, `Cache-Control: no-store`)
```json
{
  "userId": 10042,
  "username": "new_ops_admin",
  "temporaryPassword": "<generated-16-char-password>",
  "mustChangePassword": true
}
```

---

## Safety & Concurrency Guarantees

- **Self-Action Block (`409 ADMIN_SELF_ACTION_FORBIDDEN`)**: An admin cannot deactivate, reactivate, soft-delete, or reset-password on their own account (self password changes use `POST /api/v1/admin/auth/change-password`).
- **Admin-Only Target Lookup (`404 ADMIN_NOT_FOUND`)**: Missing IDs, `CUSTOMER` IDs, and `HELPER` IDs all return the same `404 ADMIN_NOT_FOUND` without disclosing non-admin account existence.
- **Last Active Admin Protection (`409 LAST_ACTIVE_ADMIN_PROTECTED`)**: Deactivate and delete acquire `FOR UPDATE` row locks across admin rows in deterministic ascending user ID order before counting active non-deleted admins, preventing concurrent requests from leaving zero active admins or deadlocking.
- **Lifecycle State Conflicts (`409`)**:
  - `USERNAME_TAKEN` (duplicate active username)
  - `ADMIN_ALREADY_INACTIVE` (deactivate on already deactivated non-deleted admin)
  - `ADMIN_ALREADY_ACTIVE` (reactivate on already active admin)
  - `ADMIN_ALREADY_DELETED` (deactivate / reactivate / delete / reset-password on soft-deleted admin)

---

## First-Login Flow for Panel-Created Admins

1. Admin A calls `POST /api/v1/admin/admins` and delivers `temporaryPassword` securely out-of-band.
2. Admin B calls `POST /api/v1/admin/auth/login` with `username` and `temporaryPassword` -> `nextStep: "TOTP_ENROLLMENT"`.
3. Admin B enrolls via `POST /api/v1/admin/auth/totp/enroll` and `POST /api/v1/admin/auth/totp/enroll/verify`.
4. Admin B logs in via `POST /api/v1/admin/auth/login` -> `POST /api/v1/admin/auth/totp/verify` -> receives tokens with `mustChangePassword: true`.
5. Any route other than `GET /api/v1/admin/auth/me`, `POST /api/v1/admin/auth/change-password`, and `POST /api/v1/admin/auth/logout` returns `403 PASSWORD_CHANGE_REQUIRED`.
6. Admin B submits `POST /api/v1/admin/auth/change-password` (`username`, `currentPassword`, `newPassword`, `totpCode`) -> receives fresh tokens (`mustChangePassword: false`) and gains full dashboard access. *(Note: `enroll/verify`, `totp/verify`, and `change-password` each advance `last_totp_step`, so consecutive TOTP codes cannot be reused within the same 30-second window.)*

## Deployment Notes

- Deploy the backend first so Flyway migration `V16` runs before new admin management UI features are exposed.
- Existing admins remain unaffected (`must_change_password = false`, `token_version = 0`).
- The first admin on a fresh deployment is still provisioned via the terminal runner (`AdminCredentialProvisioningRunner`); additional admins are created via `POST /api/v1/admin/admins`.
