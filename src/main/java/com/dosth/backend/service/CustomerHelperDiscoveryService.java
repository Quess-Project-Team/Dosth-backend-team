package com.dosth.backend.service;

import com.dosth.backend.common.exception.ApiException;
import com.dosth.backend.dto.CustomerMobileDtos.CustomerPageResponse;
import com.dosth.backend.dto.CustomerMobileDtos.HelperReviewResponse;
import com.dosth.backend.dto.CustomerMobileDtos.PublicHelperResponse;
import com.dosth.backend.dto.ProfilePictureUrls;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

@Service
public class CustomerHelperDiscoveryService {

    private final JdbcTemplate jdbc;

    public CustomerHelperDiscoveryService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Transactional(readOnly = true)
    public CustomerPageResponse<PublicHelperResponse> discoverHelpers(
            Long categoryId,
            int page,
            int size
    ) {
        if (page < 0) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_PAGE", "Page must not be negative");
        }
        if (size < 1 || size > 100) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_SIZE", "Size must be between 1 and 100");
        }

        StringBuilder where = new StringBuilder("""
            WHERE hp.approval_status = 'APPROVED'
              AND u.status = 'ACTIVE'
            """);
        List<Object> params = new ArrayList<>();

        if (categoryId != null && categoryId > 0) {
            where.append(" AND EXISTS (SELECT 1 FROM helper_categories hc WHERE hc.helper_id = hp.user_id AND hc.category_id = ?) ");
            params.add(categoryId);
        }

        String countSql = "SELECT count(*) FROM helper_profiles hp JOIN users u ON u.id = hp.user_id " + where;
        Long totalElements = jdbc.queryForObject(countSql, Long.class, params.toArray());
        long total = totalElements != null ? totalElements : 0;

        String selectSql = """
            SELECT hp.user_id AS id, hp.full_name,
                   hp.photo_object_key, hp.photo_media_type, hp.photo_size_bytes, hp.photo_sha256,
                   hp.rating_average, hp.rating_count, hp.acceptance_rate,
                   COALESCE((
                       SELECT string_agg(c.name, ', ')
                       FROM helper_categories hc
                       JOIN categories c ON c.id = hc.category_id
                       WHERE hc.helper_id = hp.user_id
                   ), '') AS category_names
            FROM helper_profiles hp
            JOIN users u ON u.id = hp.user_id
            """ + where + " ORDER BY hp.rating_average DESC, hp.rating_count DESC, hp.user_id ASC LIMIT ? OFFSET ?";

        params.add(size);
        params.add((long) page * size);

        List<PublicHelperResponse> content = jdbc.query(selectSql, (rs, rowNum) -> mapPublicHelper(rs), params.toArray());

        int totalPages = size > 0 ? (int) Math.ceil((double) total / size) : 0;
        return new CustomerPageResponse<>(
                content,
                page,
                size,
                total,
                totalPages,
                page == 0,
                page >= totalPages - 1
        );
    }

    @Transactional(readOnly = true)
    public PublicHelperResponse getHelperProfile(Long helperId) {
        if (helperId == null || helperId <= 0) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_HELPER", "A valid helper ID is required");
        }

        String sql = """
            SELECT hp.user_id AS id, hp.full_name,
                   hp.photo_object_key, hp.photo_media_type, hp.photo_size_bytes, hp.photo_sha256,
                   hp.rating_average, hp.rating_count, hp.acceptance_rate,
                   COALESCE((
                       SELECT string_agg(c.name, ', ')
                       FROM helper_categories hc
                       JOIN categories c ON c.id = hc.category_id
                       WHERE hc.helper_id = hp.user_id
                   ), '') AS category_names
            FROM helper_profiles hp
            JOIN users u ON u.id = hp.user_id
            WHERE hp.user_id = ? AND hp.approval_status = 'APPROVED' AND u.status = 'ACTIVE'
            """;

        return jdbc.query(sql, (rs, rowNum) -> mapPublicHelper(rs), helperId).stream().findFirst()
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "HELPER_NOT_FOUND", "Helper is not available or not approved"));
    }

    private static PublicHelperResponse mapPublicHelper(ResultSet rs) throws SQLException {
        long helperId = rs.getLong("id");
        String catStr = rs.getString("category_names");
        List<String> categories = catStr != null && !catStr.isBlank()
                ? Arrays.asList(catStr.split(",\\s*"))
                : List.of();
        long size = rs.getLong("photo_size_bytes");
        boolean complete = !rs.wasNull()
                && size > 0
                && rs.getString("photo_object_key") != null
                && rs.getString("photo_media_type") != null;
        String sha = complete ? rs.getString("photo_sha256") : null;
        String version = ProfilePictureUrls.versionToken(sha);
        String url = version != null ? ProfilePictureUrls.publicHelperPicture(helperId, sha) : null;

        return new PublicHelperResponse(
                helperId,
                rs.getString("full_name"),
                url,
                version,
                rs.getBigDecimal("rating_average"),
                rs.getInt("rating_count"),
                rs.getBigDecimal("acceptance_rate"),
                categories
        );
    }

    @Transactional(readOnly = true)
    public List<HelperReviewResponse> getHelperReviews(Long helperId) {
        if (helperId == null || helperId <= 0) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_HELPER", "A valid helper ID is required");
        }

        String sql = """
            SELECT r.id, r.booking_id, r.score, r.comment, r.created_at, r.helper_reply
            FROM ratings r
            WHERE r.to_user_id = ? AND r.is_hidden = false
            ORDER BY r.created_at DESC
            LIMIT 50
            """;

        return jdbc.query(sql, (rs, rowNum) -> new HelperReviewResponse(
                rs.getLong("id"),
                rs.getLong("booking_id"),
                rs.getInt("score"),
                rs.getString("comment"),
                toOffsetDateTime(rs.getTimestamp("created_at")),
                rs.getString("helper_reply")
        ), helperId);
    }

    private static OffsetDateTime toOffsetDateTime(Timestamp ts) {
        return ts == null ? null : ts.toInstant().atOffset(ZoneOffset.UTC);
    }
}
