package com.dosth.backend.service;

import com.dosth.backend.common.exception.ApiException;
import com.dosth.backend.dto.ProfilePictureResponse;
import com.dosth.backend.dto.ProfilePictureUrls;
import com.dosth.backend.storage.ProfileImageStorage;
import com.dosth.backend.storage.ProfileImageStorage.OwnerRole;
import com.dosth.backend.validation.ProfileImageValidator;
import com.dosth.backend.validation.ProfileImageValidator.ValidatedProfileImage;
import java.io.IOException;
import java.io.InputStream;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.multipart.MultipartFile;

/** Manages profile picture upload, replacement, removal, and delivery for all roles. */
@Service
public class ProfilePictureService {

    private static final Logger log = LoggerFactory.getLogger(ProfilePictureService.class);

    public record UploadResult(ProfilePictureResponse response, boolean created) {}

    public record Delivery(byte[] bytes, String mediaType, String sha256) {}

    private record StoredPictureRow(String key, String mediaType, Long sizeBytes, String sha256) {
        boolean hasCompleteMetadata() {
            return key != null && mediaType != null && sizeBytes != null && sizeBytes > 0 && sha256 != null;
        }
    }

    private final JdbcTemplate jdbc;
    private final ProfileImageStorage storage;
    private final ProfileImageValidator validator;
    private final AdminAuditLogService adminAuditLogService;
    private final HelperMobileActor helperActors;

    public ProfilePictureService(
            JdbcTemplate jdbc,
            ProfileImageStorage storage,
            ProfileImageValidator validator,
            AdminAuditLogService adminAuditLogService,
            HelperMobileActor helperActors
    ) {
        this.jdbc = jdbc;
        this.storage = storage;
        this.validator = validator;
        this.adminAuditLogService = adminAuditLogService;
        this.helperActors = helperActors;
    }

    @Transactional
    public UploadResult uploadAdmin(Jwt jwt, MultipartFile file) {
        long adminId = parsePositiveId(jwt);
        requireActiveAdmin(adminId, false);
        ValidatedProfileImage validated = validator.validate(file);

        StoredPictureRow previous = lockAdmin(adminId);
        boolean created = !previous.hasCompleteMetadata();
        String newKey = storage.newKey(OwnerRole.ADMIN, adminId);
        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);

        persistFileWithCleanup(newKey, validated.bytes(), previous.key());
        jdbc.update("""
                UPDATE admin_credentials
                SET photo_object_key = ?, photo_media_type = ?, photo_size_bytes = ?,
                    photo_sha256 = ?, photo_updated_at = ?, updated_at = ?
                WHERE user_id = ?
                """, newKey, validated.mediaType(), validated.sizeBytes(), validated.sha256(), now, now, adminId);

        adminAuditLogService.logAction(
                adminId,
                "ADMIN_PROFILE_PICTURE_UPDATED",
                "ADMIN",
                adminId,
                Map.of("sha256", validated.sha256(), "sizeBytes", validated.sizeBytes())
        );

        String version = ProfilePictureUrls.versionToken(validated.sha256());
        return new UploadResult(
                new ProfilePictureResponse(
                        true,
                        version,
                        ProfilePictureUrls.adminOwnPicture(validated.sha256()),
                        validated.mediaType(),
                        validated.sizeBytes(),
                        now
                ),
                created
        );
    }

    @Transactional
    public void removeAdmin(Jwt jwt) {
        long adminId = parsePositiveId(jwt);
        StoredPictureRow previous = lockAdmin(adminId);
        if (previous.key() == null && previous.sha256() == null) {
            return;
        }
        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);
        jdbc.update("""
                UPDATE admin_credentials
                SET photo_object_key = NULL, photo_media_type = NULL, photo_size_bytes = NULL,
                    photo_sha256 = NULL, photo_updated_at = NULL, updated_at = ?
                WHERE user_id = ?
                """, now, adminId);
        scheduleAfterCommitDelete(previous.key());
        adminAuditLogService.logAction(
                adminId,
                "ADMIN_PROFILE_PICTURE_REMOVED",
                "ADMIN",
                adminId,
                Map.of("removed", true)
        );
    }

    @Transactional(readOnly = true)
    public Delivery readAdmin(Jwt jwt) {
        long adminId = parsePositiveId(jwt);
        StoredPictureRow row = requireActiveAdmin(adminId, false);
        return openDelivery(row);
    }

    @Transactional
    public UploadResult uploadCustomer(Jwt jwt, MultipartFile file) {
        long customerId = parsePositiveId(jwt);
        requireActiveCustomer(customerId, false);
        ValidatedProfileImage validated = validator.validate(file);

        requireActiveCustomer(customerId, true);
        jdbc.update("""
                INSERT INTO customer_profiles (user_id, created_at, updated_at)
                VALUES (?, now(), now())
                ON CONFLICT (user_id) DO NOTHING
                """, customerId);
        StoredPictureRow previous = lockCustomer(customerId);
        boolean created = !previous.hasCompleteMetadata();
        String newKey = storage.newKey(OwnerRole.CUSTOMER, customerId);
        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);

        persistFileWithCleanup(newKey, validated.bytes(), previous.key());
        jdbc.update("""
                UPDATE customer_profiles
                SET photo_object_key = ?, photo_media_type = ?, photo_size_bytes = ?,
                    photo_sha256 = ?, photo_updated_at = ?, updated_at = ?
                WHERE user_id = ?
                """, newKey, validated.mediaType(), validated.sizeBytes(), validated.sha256(), now, now, customerId);

        String version = ProfilePictureUrls.versionToken(validated.sha256());
        return new UploadResult(
                new ProfilePictureResponse(
                        true,
                        version,
                        ProfilePictureUrls.customerOwnPicture(validated.sha256()),
                        validated.mediaType(),
                        validated.sizeBytes(),
                        now
                ),
                created
        );
    }

    @Transactional
    public void removeCustomer(Jwt jwt) {
        long customerId = parsePositiveId(jwt);
        requireActiveCustomer(customerId, true);
        StoredPictureRow previous = lockCustomerNullable(customerId);
        if (previous == null || (previous.key() == null && previous.sha256() == null)) {
            return;
        }
        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);
        jdbc.update("""
                UPDATE customer_profiles
                SET photo_object_key = NULL, photo_media_type = NULL, photo_size_bytes = NULL,
                    photo_sha256 = NULL, photo_updated_at = NULL, updated_at = ?
                WHERE user_id = ?
                """, now, customerId);
        scheduleAfterCommitDelete(previous.key());
    }

    @Transactional(readOnly = true)
    public Delivery readCustomer(Jwt jwt) {
        long customerId = parsePositiveId(jwt);
        requireActiveCustomer(customerId, false);
        StoredPictureRow row = jdbc.query("""
                SELECT photo_object_key, photo_media_type, photo_size_bytes, photo_sha256
                FROM customer_profiles
                WHERE user_id = ?
                """, (rs, rowNum) -> mapRow(rs), customerId).stream().findFirst().orElse(null);
        return openDelivery(row);
    }

    @Transactional
    public UploadResult uploadHelper(Authentication auth, MultipartFile file) {
        long helperId = helperActors.requireHelper(auth, true);
        ValidatedProfileImage validated = validator.validate(file);

        StoredPictureRow previous = lockHelper(helperId);
        boolean created = !previous.hasCompleteMetadata();
        String newKey = storage.newKey(OwnerRole.HELPER, helperId);
        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);

        persistFileWithCleanup(newKey, validated.bytes(), previous.key());
        jdbc.update("""
                UPDATE helper_profiles
                SET photo_object_key = ?, photo_media_type = ?, photo_size_bytes = ?,
                    photo_sha256 = ?, photo_updated_at = ?, updated_at = ?
                WHERE user_id = ?
                """, newKey, validated.mediaType(), validated.sizeBytes(), validated.sha256(), now, now, helperId);

        String version = ProfilePictureUrls.versionToken(validated.sha256());
        return new UploadResult(
                new ProfilePictureResponse(
                        true,
                        version,
                        ProfilePictureUrls.helperOwnPicture(validated.sha256()),
                        validated.mediaType(),
                        validated.sizeBytes(),
                        now
                ),
                created
        );
    }

    @Transactional
    public void removeHelper(Authentication auth) {
        long helperId = helperActors.requireHelper(auth, true);
        StoredPictureRow previous = lockHelper(helperId);
        if (previous.key() == null && previous.sha256() == null) {
            return;
        }
        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);
        jdbc.update("""
                UPDATE helper_profiles
                SET photo_object_key = NULL, photo_media_type = NULL, photo_size_bytes = NULL,
                    photo_sha256 = NULL, photo_updated_at = NULL, updated_at = ?
                WHERE user_id = ?
                """, now, helperId);
        scheduleAfterCommitDelete(previous.key());
    }

    /** Called only from the authorized Admin KYC approval transaction. */
    @Transactional
    public void promoteApprovedKycPortrait(long helperId, byte[] source, String mediaType) {
        if (helperId <= 0) {
            throw new ApiException(HttpStatus.NOT_FOUND, "HELPER_NOT_FOUND", "Helper profile not found");
        }
        ValidatedProfileImage validated = validator.validate(source, mediaType);
        StoredPictureRow previous = lockHelper(helperId);
        if (previous.hasCompleteMetadata()
                && previous.sha256().trim().equalsIgnoreCase(validated.sha256())) {
            return;
        }

        String newKey = storage.newKey(OwnerRole.HELPER, helperId);
        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);
        persistFileWithCleanup(newKey, validated.bytes(), previous.key());
        jdbc.update("""
                UPDATE helper_profiles
                SET photo_object_key = ?, photo_media_type = ?, photo_size_bytes = ?,
                    photo_sha256 = ?, photo_updated_at = ?, updated_at = ?
                WHERE user_id = ?
                """, newKey, validated.mediaType(), validated.sizeBytes(), validated.sha256(), now, now, helperId);
    }

    @Transactional(readOnly = true)
    public Delivery readHelper(Authentication auth) {
        long helperId = helperActors.requireHelperReadOnly(auth);
        StoredPictureRow row = jdbc.query("""
                SELECT photo_object_key, photo_media_type, photo_size_bytes, photo_sha256
                FROM helper_profiles
                WHERE user_id = ?
                """, (rs, rowNum) -> mapRow(rs), helperId).stream().findFirst().orElse(null);
        return openDelivery(row);
    }

    @Transactional(readOnly = true)
    public Delivery readPublicHelper(long helperId, String requestedVersion) {
        if (helperId <= 0) {
            throw pictureNotFound();
        }
        StoredPictureRow row = jdbc.query("""
                SELECT hp.photo_object_key, hp.photo_media_type, hp.photo_size_bytes, hp.photo_sha256
                FROM helper_profiles hp
                JOIN users u ON u.id = hp.user_id
                WHERE hp.user_id = ?
                  AND u.role = 'HELPER'
                  AND u.status = 'ACTIVE'
                  AND hp.approval_status = 'APPROVED'
                """, (rs, rowNum) -> mapRow(rs), helperId).stream().findFirst().orElse(null);

        if (row == null || !row.hasCompleteMetadata() || !ProfilePictureUrls.matchesVersion(requestedVersion, row.sha256())) {
            throw pictureNotFound();
        }
        return openDelivery(row);
    }

    private Delivery openDelivery(StoredPictureRow row) {
        if (row == null || !row.hasCompleteMetadata()) {
            throw pictureNotFound();
        }
        String sha = row.sha256().trim();
        try (InputStream stream = storage.open(row.key(), row.sizeBytes(), sha)) {
            return new Delivery(stream.readAllBytes(), row.mediaType(), sha);
        } catch (ApiException e) {
            throw e;
        } catch (IOException e) {
            throw new ApiException(
                    HttpStatus.SERVICE_UNAVAILABLE,
                    "PROFILE_STORAGE_UNAVAILABLE",
                    "Profile picture storage is temporarily unavailable"
            );
        }
    }

    private void persistFileWithCleanup(String newKey, byte[] bytes, String oldKey) {
        storage.put(newKey, bytes);
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCompletion(int status) {
                    if (status != STATUS_COMMITTED) {
                        deleteQuietly(newKey);
                    }
                }

                @Override
                public void afterCommit() {
                    if (oldKey != null && !oldKey.equals(newKey)) {
                        deleteQuietly(oldKey);
                    }
                }
            });
        } else if (oldKey != null && !oldKey.equals(newKey)) {
            deleteQuietly(oldKey);
        }
    }

    private void scheduleAfterCommitDelete(String oldKey) {
        if (oldKey == null) {
            return;
        }
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    deleteQuietly(oldKey);
                }
            });
        } else {
            deleteQuietly(oldKey);
        }
    }

    private void deleteQuietly(String key) {
        if (key == null) {
            return;
        }
        try {
            storage.delete(key);
        } catch (Exception ex) {
            log.warn("Could not remove retired profile picture object ({})", ex.getClass().getSimpleName());
        }
    }

    private StoredPictureRow lockAdmin(long adminId) {
        return requireActiveAdmin(adminId, true);
    }

    private StoredPictureRow requireActiveAdmin(long adminId, boolean forUpdate) {
        String sql = """
                SELECT u.status::text AS user_status, ac.deleted_at,
                       ac.photo_object_key, ac.photo_media_type, ac.photo_size_bytes, ac.photo_sha256
                FROM users u
                JOIN admin_credentials ac ON ac.user_id = u.id
                WHERE u.id = ? AND u.role = 'ADMIN'
                """ + (forUpdate ? " FOR UPDATE OF u, ac" : "");
        return jdbc.query(sql, rs -> {
            if (!rs.next()) {
                throw new ApiException(HttpStatus.NOT_FOUND, "ADMIN_NOT_FOUND", "Admin profile not found");
            }
            if (!"ACTIVE".equalsIgnoreCase(rs.getString("user_status")) || rs.getTimestamp("deleted_at") != null) {
                throw new ApiException(HttpStatus.UNAUTHORIZED, "ACCOUNT_INACTIVE", "Admin account is not active");
            }
            return mapRow(rs);
        }, adminId);
    }

    private void requireActiveCustomer(long customerId, boolean forUpdate) {
        String sql = "SELECT role::text, status::text FROM users WHERE id = ?" + (forUpdate ? " FOR UPDATE" : "");
        String[] userState = jdbc.query(sql, rs -> {
            if (!rs.next()) {
                return null;
            }
            return new String[] { rs.getString(1), rs.getString(2) };
        }, customerId);
        if (userState == null) {
            throw new ApiException(HttpStatus.NOT_FOUND, "CUSTOMER_NOT_FOUND", "Customer not found");
        }
        if (!"CUSTOMER".equals(userState[0])) {
            throw new ApiException(HttpStatus.FORBIDDEN, "FORBIDDEN", "Only customers may access this profile picture");
        }
        if (!"ACTIVE".equals(userState[1])) {
            throw new ApiException(HttpStatus.FORBIDDEN, "ACCOUNT_SUSPENDED", "Customer account is not active");
        }
    }

    private StoredPictureRow lockCustomer(long customerId) {
        StoredPictureRow row = lockCustomerNullable(customerId);
        if (row == null) {
            throw new ApiException(HttpStatus.NOT_FOUND, "CUSTOMER_NOT_FOUND", "Customer profile not found");
        }
        return row;
    }

    private StoredPictureRow lockCustomerNullable(long customerId) {
        return jdbc.query("""
                SELECT photo_object_key, photo_media_type, photo_size_bytes, photo_sha256
                FROM customer_profiles
                WHERE user_id = ?
                FOR UPDATE
                """, (rs, rowNum) -> mapRow(rs), customerId).stream().findFirst().orElse(null);
    }

    private StoredPictureRow lockHelper(long helperId) {
        return jdbc.query("""
                SELECT photo_object_key, photo_media_type, photo_size_bytes, photo_sha256
                FROM helper_profiles
                WHERE user_id = ?
                FOR UPDATE
                """, (rs, rowNum) -> mapRow(rs), helperId).stream().findFirst()
                .orElseThrow(() -> new ApiException(HttpStatus.FORBIDDEN, "FORBIDDEN", "A current active Helper account is required"));
    }

    private static StoredPictureRow mapRow(java.sql.ResultSet rs) throws java.sql.SQLException {
        long size = rs.getLong("photo_size_bytes");
        Long sizeObj = rs.wasNull() ? null : size;
        return new StoredPictureRow(
                rs.getString("photo_object_key"),
                rs.getString("photo_media_type"),
                sizeObj,
                rs.getString("photo_sha256")
        );
    }

    private static long parsePositiveId(Jwt jwt) {
        if (jwt == null || jwt.getSubject() == null || jwt.getSubject().isBlank()) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "UNAUTHORIZED", "Authentication required");
        }
        try {
            long id = Long.parseLong(jwt.getSubject().trim());
            if (id <= 0) {
                throw new NumberFormatException();
            }
            return id;
        } catch (NumberFormatException ex) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "UNAUTHORIZED", "Invalid authentication subject");
        }
    }

    private static ApiException pictureNotFound() {
        return new ApiException(HttpStatus.NOT_FOUND, "PROFILE_PICTURE_NOT_FOUND", "Profile picture not found");
    }
}
