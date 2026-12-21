# Profile Picture API

Unified profile picture upload, replacement, removal, and delivery for Admin, Customer, and Helper accounts.

## Storage Configuration

- `profile.storage.provider`: Storage backend selector (`local` by default; allows future S3 swap without changing controllers or services).
- `profile.storage.root` (`DOSTH_PROFILE_UPLOAD_DIR`, default `uploads/profile-pictures`): Private local directory root (mounted at `/app/uploads/profile-pictures` in `compose.yaml`).
- Keys:
  - `admins/<userId>/<32hex>.png`
  - `customers/<userId>/<32hex>.png`
  - `helpers/<userId>/<32hex>.png`
- Validation & normalization:
  - Accepts multipart part named `file`.
  - Genuine PNG or JPEG magic bytes matching declared `Content-Type` (`image/png` or `image/jpeg`).
  - Max `5 MiB`, max `4096x4096`, max `16M` pixels.
  - Center-crops to a 1:1 square, resizes to `512x512`, and re-encodes to a clean PNG buffer (strips EXIF/GPS metadata).

## Endpoints

### Admin (`ROLE_ADMIN`)
- `PUT /api/v1/admin/auth/me/profile-picture` (`multipart/form-data`, part `file`) — Upload or replace own profile picture (`201 Created` on first upload, `200 OK` on replace).
- `DELETE /api/v1/admin/auth/me/profile-picture` — Idempotent removal (`204 No Content`).
- `GET` / `HEAD /api/v1/admin/auth/me/profile-picture` — Binary PNG delivery with `ETag`, `If-None-Match` -> `304`, `Cache-Control: private, max-age=0, must-revalidate`, `X-Content-Type-Options: nosniff`, `404` when absent or legacy-only.
- `GET /api/v1/admin/auth/me` includes `hasProfilePicture` (`boolean`) and `profilePictureVersion` (`string | null`).
- Admin upload and remove actions record `ADMIN_PROFILE_PICTURE_UPDATED` and `ADMIN_PROFILE_PICTURE_REMOVED` in `audit_logs`.

### Customer (`ROLE_CUSTOMER`)
- `PUT /api/v1/customers/me/profile-picture` (`multipart/form-data`, part `file`)
- `DELETE /api/v1/customers/me/profile-picture`
- `GET` / `HEAD /api/v1/customers/me/profile-picture` (`Cache-Control: private, max-age=0, must-revalidate`)
- `GET` / `PATCH /api/v1/customers/me` responses include `hasProfilePicture` and `profilePictureVersion`.

### Helper (`ROLE_HELPER`) & Public Discovery
- `PUT /api/v1/helpers/me/profile-picture` (`multipart/form-data`, part `file`)
- `DELETE /api/v1/helpers/me/profile-picture`
- `GET` / `HEAD /api/v1/helpers/me/profile-picture` (`Cache-Control: private, max-age=0, must-revalidate`)
- `GET /api/v1/helpers/me/profile` and `/api/v1/helpers/me/dashboard` (`profile`) include `has_profile_picture` and `profile_picture_version`.
- `GET` / `HEAD /api/v1/public/helpers/{id}/profile-picture?v=<version>` (`permitAll`) — Served only when the helper is `ACTIVE` and `APPROVED` (`Cache-Control: public, max-age=0, must-revalidate`, `ETag` + `304`, `404` otherwise or when legacy-only).
- `GET /api/v1/helpers` and `GET /api/v1/helpers/{id}` expose `profilePictureUrl` and `profilePictureVersion` instead of raw `photoObjectKey`.
- `PATCH /api/v1/admin/helpers/{id}` no longer accepts or overwrites `photo_object_key` (`400 Bad Request` if included).

## Errors (`ApiError` Envelope)
- `400 VALIDATION_ERROR`: missing/empty `file` part, unreadable/corrupt image, or dimension limits exceeded.
- `413 UPLOAD_TOO_LARGE`: file exceeds `5 MiB` (including Tomcat `MaxUploadSizeExceededException`).
- `415 UNSUPPORTED_MEDIA_TYPE`: non-multipart request or non-PNG/JPEG content/signature mismatch.
- `404 PROFILE_PICTURE_NOT_FOUND`: no valid stored profile picture (including legacy `photo_object_key` without metadata) or helper not `ACTIVE` + `APPROVED`.
