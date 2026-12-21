package com.dosth.backend.service;

import com.dosth.backend.common.exception.ApiException;
import com.dosth.backend.dto.AdminProfileResponse;
import com.dosth.backend.dto.ProfilePictureUrls;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class AdminProfileService {

    private final JdbcTemplate jdbcTemplate;

    public AdminProfileService(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    @Transactional(readOnly = true)
    public AdminProfileResponse getProfile(Jwt jwt) {
        Long userId = Long.valueOf(jwt.getSubject());

        String sql = """
            SELECT u.id, u.role::text as role, u.status::text as status,
                   ac.username, ac.totp_enabled, ac.created_at, ac.updated_at,
                   ac.must_change_password, ac.deleted_at,
                   ac.photo_object_key, ac.photo_media_type, ac.photo_size_bytes, ac.photo_sha256
            FROM users u
            JOIN admin_credentials ac ON ac.user_id = u.id
            WHERE u.id = ?
            """;

        return jdbcTemplate.query(sql, rs -> {
            if (!rs.next()) {
                throw new ApiException(HttpStatus.NOT_FOUND, "ADMIN_NOT_FOUND", "Admin profile not found");
            }

            String status = rs.getString("status");
            if (!"ACTIVE".equalsIgnoreCase(status) || rs.getTimestamp("deleted_at") != null) {
                throw new ApiException(HttpStatus.UNAUTHORIZED, "ACCOUNT_INACTIVE", "Admin account is not active");
            }

            Instant exp = jwt.getExpiresAt();
            OffsetDateTime tokenExpiresAt = exp != null ? exp.atOffset(ZoneOffset.UTC) : null;
            long photoSize = rs.getLong("photo_size_bytes");
            boolean hasPhotoSize = !rs.wasNull() && photoSize > 0;
            String sha256 = rs.getString("photo_sha256");
            String version = (rs.getString("photo_object_key") != null
                    && rs.getString("photo_media_type") != null
                    && hasPhotoSize)
                    ? ProfilePictureUrls.versionToken(sha256)
                    : null;

            return new AdminProfileResponse(
                    rs.getLong("id"),
                    rs.getString("username"),
                    rs.getString("role"),
                    status,
                    rs.getBoolean("totp_enabled"),
                    rs.getObject("created_at", OffsetDateTime.class),
                    rs.getObject("updated_at", OffsetDateTime.class),
                    tokenExpiresAt,
                    rs.getBoolean("must_change_password"),
                    version != null,
                    version
            );
        }, userId);
    }
}
