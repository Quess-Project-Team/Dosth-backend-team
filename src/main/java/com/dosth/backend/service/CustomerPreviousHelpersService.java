package com.dosth.backend.service;

import com.dosth.backend.common.exception.ApiException;
import com.dosth.backend.dto.CustomerMobileDtos.CustomerPageResponse;
import com.dosth.backend.dto.CustomerPreviousHelperDtos.LastCompletedService;
import com.dosth.backend.dto.CustomerPreviousHelperDtos.PreviousHelperResponse;
import com.dosth.backend.dto.ProfilePictureUrls;
import java.sql.Array;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class CustomerPreviousHelpersService {
    private static final String HISTORY_SQL = """
            WITH successful_bookings AS (
                SELECT b.id AS booking_id, b.helper_id, b.category_id, c.name AS category_name,
                       js.ended_at,
                       array_remove(array_agg(t.id ORDER BY t.id), NULL) AS task_ids,
                       array_remove(array_agg(t.name ORDER BY t.id), NULL) AS task_names
                FROM bookings b
                JOIN job_sessions js ON js.booking_id = b.id AND js.ended_at IS NOT NULL
                JOIN categories c ON c.id = b.category_id
                LEFT JOIN booking_items bi ON bi.booking_id = b.id
                LEFT JOIN tasks t ON t.id = bi.task_id AND t.category_id = b.category_id
                WHERE b.customer_id = ?
                  AND b.helper_id IS NOT NULL
                  AND b.status::text IN ('COMPLETED', 'PAID')
                GROUP BY b.id, b.helper_id, b.category_id, c.name, js.ended_at
            ), ranked AS (
                SELECT s.*,
                       count(*) OVER (PARTITION BY s.helper_id) AS completed_booking_count,
                       row_number() OVER (
                           PARTITION BY s.helper_id ORDER BY s.ended_at DESC, s.booking_id DESC
                       ) AS helper_rank
                FROM successful_bookings s
            )
            SELECT r.helper_id, hp.full_name, hp.photo_object_key, hp.photo_media_type,
                   hp.photo_size_bytes, hp.photo_sha256, hp.approval_status,
                   u.status::text AS account_status, hp.rating_average, hp.rating_count,
                   r.category_id, r.category_name, r.task_ids, r.task_names,
                   r.ended_at AS last_booking_at, r.completed_booking_count
            FROM ranked r
            JOIN helper_profiles hp ON hp.user_id = r.helper_id
            JOIN users u ON u.id = hp.user_id
            WHERE r.helper_rank = 1
            """;

    private final JdbcTemplate jdbc;

    public CustomerPreviousHelpersService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Transactional(readOnly = true)
    public CustomerPageResponse<PreviousHelperResponse> list(long customerId, String sort, int page, int size) {
        if (page < 0) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_PAGE", "Page must not be negative");
        }
        if (size < 1 || size > 100) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_SIZE", "Size must be between 1 and 100");
        }
        String normalizedSort = sort == null || sort.isBlank() ? "RECENT" : sort.trim().toUpperCase(java.util.Locale.ROOT);
        if (!List.of("RECENT", "TOP_RATED").contains(normalizedSort)) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_SORT", "Sort must be RECENT or TOP_RATED");
        }
        if (!Boolean.TRUE.equals(jdbc.queryForObject(
                "SELECT EXISTS(SELECT 1 FROM users WHERE id = ? AND role = 'CUSTOMER' AND status = 'ACTIVE')",
                Boolean.class, customerId))) {
            throw new ApiException(HttpStatus.FORBIDDEN, "ACTIVE_CUSTOMER_REQUIRED", "An active customer account is required");
        }

        List<PreviousHelperResponse> helpers = jdbc.query(HISTORY_SQL,
                (rs, rowNum) -> map(rs), customerId);
        Comparator<PreviousHelperResponse> recent = Comparator
                .comparing(PreviousHelperResponse::lastBookingAt, Comparator.nullsLast(Comparator.reverseOrder()))
                .thenComparing(PreviousHelperResponse::id);
        Comparator<PreviousHelperResponse> ordering = normalizedSort.equals("TOP_RATED")
                ? Comparator.comparing(PreviousHelperResponse::ratingAverage,
                                Comparator.nullsLast(Comparator.reverseOrder()))
                        .thenComparing(PreviousHelperResponse::ratingCount, Comparator.reverseOrder())
                        .thenComparing(recent)
                : recent;
        helpers.sort(ordering);

        long total = helpers.size();
        long offset = (long) page * size;
        int from = (int) Math.min(total, offset);
        int to = (int) Math.min(total, offset + size);
        List<PreviousHelperResponse> content = List.copyOf(helpers.subList(from, to));
        int totalPages = (int) Math.ceil((double) total / size);
        return new CustomerPageResponse<>(content, page, size, total, totalPages,
                page == 0, page >= totalPages - 1);
    }

    private PreviousHelperResponse map(ResultSet rs) throws SQLException {
        long id = rs.getLong("helper_id");
        long photoSize = rs.getLong("photo_size_bytes");
        boolean completePicture = !rs.wasNull() && photoSize > 0
                && rs.getString("photo_object_key") != null
                && rs.getString("photo_media_type") != null;
        String version = completePicture ? ProfilePictureUrls.versionToken(rs.getString("photo_sha256")) : null;
        boolean publiclyVisible = "ACTIVE".equals(rs.getString("account_status"))
                && "APPROVED".equals(rs.getString("approval_status"));
        String pictureUrl = publiclyVisible && version != null
                ? ProfilePictureUrls.publicHelperPicture(id, rs.getString("photo_sha256")) : null;
        return new PreviousHelperResponse(
                id,
                rs.getString("full_name"),
                pictureUrl,
                version,
                rs.getBigDecimal("rating_average"),
                rs.getInt("rating_count"),
                rs.getObject("last_booking_at", OffsetDateTime.class),
                new LastCompletedService(rs.getLong("category_id"), rs.getString("category_name"),
                        longs(rs.getArray("task_ids")), strings(rs.getArray("task_names"))),
                rs.getLong("completed_booking_count"));
    }

    private static List<Long> longs(Array value) throws SQLException {
        if (value == null) return List.of();
        Object raw = value.getArray();
        List<Long> result = new ArrayList<>();
        for (Object item : (Object[]) raw) if (item instanceof Number number) result.add(number.longValue());
        return List.copyOf(result);
    }

    private static List<String> strings(Array value) throws SQLException {
        if (value == null) return List.of();
        Object raw = value.getArray();
        List<String> result = new ArrayList<>();
        for (Object item : (Object[]) raw) if (item != null) result.add(item.toString());
        return List.copyOf(result);
    }
}
