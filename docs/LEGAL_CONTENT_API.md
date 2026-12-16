# Legal Content API (Terms & Privacy Policy)

Provides managed plain-text/Markdown legal documents (**Terms and Conditions** and **Privacy Policy**) per audience (`customer` and `helper`), plus a lightweight public versions endpoint for mobile update prompts.

- Documents are stored as normalized plain text / Markdown (max `100,000` characters, trimmed, `\r\n`/`\r` normalized to `\n`). The backend never converts or renders HTML.
- Each `(audience, type)` slot maintains a single live document with an integer `version` starting at `0` (empty/unpublished) and incrementing by `+1` on every successful save.
- **No user consent records are tracked on the backend**; mobile clients compare server versions against locally cached versions.

---

## Endpoints Summary

| Method | Path | Auth | Cache-Control | Audit Action |
|---|---|---|---|---|
| `GET` | `/api/v1/public/legal/versions` | Public (`permitAll`) | `public, max-age=60` (+ `ETag` / `304`) | — |
| `GET` | `/api/v1/public/legal/{audience}/{type}` | Public (`permitAll`) | `public, max-age=300` (+ `ETag` / `304`) | — |
| `GET` | `/api/v1/admin/legal` | Bearer `ADMIN` | `no-store` | — |
| `PUT` | `/api/v1/admin/legal/{audience}/{type}` | Bearer `ADMIN` | `no-store` | `LEGAL_DOCUMENT_UPDATED` |

Valid path values (case-insensitive):
- `{audience}`: `customer` | `helper`
- `{type}`: `terms` | `privacy`

---

## 1. Public Endpoints

### 1.1 Get Published Document Versions (`GET /api/v1/public/legal/versions`)

Returns version metadata for all 4 legal documents, including unpublished ones (`version: 0`, `updatedAt: null`).

#### Response (`200 OK`, `ETag`, `Cache-Control: max-age=60, public`)
```json
{
  "documents": [
    {
      "audience": "customer",
      "type": "terms",
      "version": 2,
      "updatedAt": "2026-12-16T05:45:00Z"
    },
    {
      "audience": "customer",
      "type": "privacy",
      "version": 1,
      "updatedAt": "2026-12-16T05:30:00Z"
    },
    {
      "audience": "helper",
      "type": "terms",
      "version": 0,
      "updatedAt": null
    },
    {
      "audience": "helper",
      "type": "privacy",
      "version": 0,
      "updatedAt": null
    }
  ]
}
```
Supports conditional `If-None-Match` -> `304 Not Modified`.

### 1.2 Get Public Legal Document (`GET /api/v1/public/legal/{audience}/{type}`)

#### Response (`200 OK`, `ETag`, `Cache-Control: max-age=300, public`)
```json
{
  "audience": "customer",
  "type": "terms",
  "title": "Terms and Conditions",
  "content": "# Terms and Conditions\n\nWelcome to Dosth.",
  "version": 2,
  "updatedAt": "2026-12-16T05:45:00Z"
}
```
- `title` is `"Terms and Conditions"` for `terms` or `"Privacy Policy"` for `privacy`.
- Returns `404 Not Found` (`LEGAL_CONTENT_NOT_PUBLISHED`) while `version == 0`.
- Returns `400 Bad Request` (`INVALID_PARAMETER`) for unknown `{audience}` or `{type}`.
- Supports conditional `If-None-Match` -> `304 Not Modified`.

---

## 2. Admin Endpoints

Requires `Authorization: Bearer <admin-access-token>` (`ROLE_ADMIN`, subject to `AdminSessionValidationFilter`).

### 2.1 List All Legal Documents (`GET /api/v1/admin/legal`)

#### Response (`200 OK`, `Cache-Control: no-store`)
```json
{
  "documents": [
    {
      "audience": "customer",
      "type": "terms",
      "content": "# Terms and Conditions\n\nWelcome to Dosth.",
      "version": 2,
      "updatedAt": "2026-12-16T05:45:00Z",
      "updatedBy": 10001
    }
  ]
}
```

### 2.2 Update Legal Document (`PUT /api/v1/admin/legal/{audience}/{type}`)

Updates a legal document using optimistic version checking (`WHERE version = expectedVersion`).

#### Request
```json
{
  "content": "# Terms and Conditions\n\nUpdated terms...",
  "expectedVersion": 2
}
```

#### Normalization & Validation
- Leading/trailing whitespace is trimmed; `\r\n` and `\r` are normalized to `\n`.
- Blank content or content exceeding `100,000` characters after normalization returns `400 VALIDATION_ERROR` with `fieldErrors`.
- Missing or negative `expectedVersion` returns `400 VALIDATION_ERROR` with `fieldErrors`.

#### Response (`200 OK`, `Cache-Control: no-store`)
```json
{
  "audience": "customer",
  "type": "terms",
  "content": "# Terms and Conditions\n\nUpdated terms...",
  "version": 3,
  "updatedAt": "2026-12-16T06:00:00Z",
  "updatedBy": 10001
}
```
Writes audit entry `LEGAL_DOCUMENT_UPDATED` on `entity_type = "legal_documents"` with metadata `{ "audience", "type", "version" }` (content is never stored in audit metadata or logs).

#### Error Codes
- `400 INVALID_PARAMETER`: Invalid `{audience}` or `{type}`.
- `400 VALIDATION_ERROR`: Blank content, length `> 100,000`, or missing/negative `expectedVersion`.
- `401 UNAUTHORIZED` / `403 FORBIDDEN`: Missing/invalid admin token or non-`ADMIN` role.
- `409 LEGAL_VERSION_CONFLICT`: `"This text was updated by another admin. Reload and try again."` when `expectedVersion` does not match the current database version.

---

## 3. Mobile Popup Flow

1. Mobile caches `{ acceptedTermsVersion, acceptedPrivacyVersion }` locally per role (`customer` or `helper`).
2. On app launch / session restore, mobile calls `GET /api/v1/public/legal/versions` (optionally passing `If-None-Match`).
3. For the active user's audience, if `server.version > 0` and `localAcceptedVersion < server.version`, mobile fetches `GET /api/v1/public/legal/{audience}/{type}` and displays the updated plain-text/Markdown document in an acknowledgment modal before updating its local cached version.
