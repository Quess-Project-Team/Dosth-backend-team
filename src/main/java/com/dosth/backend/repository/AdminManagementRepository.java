package com.dosth.backend.repository;

import com.dosth.backend.dto.AdminAccountPageResponse;
import com.dosth.backend.dto.AdminAccountSummaryResponse;
import com.dosth.backend.dto.AdminActorRef;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class AdminManagementRepository {

    private final JdbcTemplate jdbcTemplate;

    public AdminManagementRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public Optional<Long> insertAdminUserIfPhoneAvailable(String phone) {
        List<Long> ids = jdbcTemplate.queryForList(
                """
                INSERT INTO users (phone, role, status, created_at, updated_at)
                VALUES (?, CAST('ADMIN' AS user_role), CAST('ACTIVE' AS user_status), NOW(), NOW())
                ON CONFLICT (phone) DO NOTHING
                RETURNING id
                """,
                Long.class,
                phone
        );
        return ids.isEmpty() ? Optional.empty() : Optional.of(ids.get(0));
    }

    /**
     * Locks all ADMIN user + credential rows in deterministic ascending user ID order
     * so concurrent admin lifecycle mutations cannot deadlock or race past last-admin checks.
     */
    public List<LockedAdminRow> lockAllAdminRowsOrdered() {
        String sql = """
                SELECT u.id AS user_id,
                       u.status::text AS user_status,
                       ac.id AS credential_id,
                       ac.username AS username,
                       ac.deleted_at AS deleted_at
                FROM users u
                JOIN admin_credentials ac ON ac.user_id = u.id
                WHERE u.role = 'ADMIN'::user_role
                ORDER BY u.id ASC
                FOR UPDATE OF u, ac
                """;
        return jdbcTemplate.query(sql, (rs, rowNum) -> new LockedAdminRow(
                rs.getLong("user_id"),
                rs.getString("user_status"),
                rs.getLong("credential_id"),
                rs.getString("username"),
                rs.getObject("deleted_at", OffsetDateTime.class)
        ));
    }

    public AdminAccountPageResponse findAdmins(
            String statusFilter,
            String searchQuery,
            boolean includeDeleted,
            Long currentAdminUserId,
            int page,
            int size
    ) {
        StringBuilder where = new StringBuilder(" WHERE u.role = 'ADMIN'::user_role");
        List<Object> params = new ArrayList<>();

        if (!includeDeleted) {
            where.append(" AND ac.deleted_at IS NULL");
        }
        if (statusFilter != null && !statusFilter.isBlank()) {
            where.append(" AND u.status = CAST(? AS user_status)");
            params.add(statusFilter.trim().toUpperCase(Locale.ROOT));
        }
        if (searchQuery != null && !searchQuery.isBlank()) {
            where.append(" AND LOWER(ac.username) LIKE ? ESCAPE '\\'");
            params.add("%" + escapeLike(searchQuery.trim().toLowerCase(Locale.ROOT)) + "%");
        }

        String countSql = "SELECT COUNT(*) FROM users u JOIN admin_credentials ac ON ac.user_id = u.id" + where;
        Long totalElementsObj = jdbcTemplate.queryForObject(countSql, Long.class, params.toArray());
        long totalElements = totalElementsObj != null ? totalElementsObj : 0L;

        String dataSql = """
                SELECT u.id AS user_id,
                       ac.username AS username,
                       u.status::text AS status,
                       ac.must_change_password AS must_change_password,
                       ac.totp_enabled AS totp_enabled,
                       ac.created_at AS created_at,
                       ac.created_by AS created_by,
                       creator_ac.username AS created_by_username,
                       ac.deleted_at AS deleted_at
                FROM users u
                JOIN admin_credentials ac ON ac.user_id = u.id
                LEFT JOIN admin_credentials creator_ac ON creator_ac.user_id = ac.created_by
                """ + where + " ORDER BY ac.created_at DESC, u.id DESC LIMIT ? OFFSET ?";

        List<Object> dataParams = new ArrayList<>(params);
        dataParams.add(size);
        dataParams.add((long) page * size);

        List<AdminAccountSummaryResponse> content = jdbcTemplate.query(
                dataSql,
                (rs, rowNum) -> mapSummaryRow(rs, currentAdminUserId),
                dataParams.toArray()
        );

        int totalPages = totalElements == 0 ? 0 : (int) Math.ceil((double) totalElements / size);
        boolean first = page == 0;
        boolean last = totalPages == 0 || page >= totalPages - 1;

        return new AdminAccountPageResponse(content, page, size, totalElements, totalPages, first, last);
    }

    public Optional<AdminAccountSummaryResponse> findSummaryByUserId(Long userId, Long currentAdminUserId) {
        String sql = """
                SELECT u.id AS user_id,
                       ac.username AS username,
                       u.status::text AS status,
                       ac.must_change_password AS must_change_password,
                       ac.totp_enabled AS totp_enabled,
                       ac.created_at AS created_at,
                       ac.created_by AS created_by,
                       creator_ac.username AS created_by_username,
                       ac.deleted_at AS deleted_at
                FROM users u
                JOIN admin_credentials ac ON ac.user_id = u.id
                LEFT JOIN admin_credentials creator_ac ON creator_ac.user_id = ac.created_by
                WHERE u.role = 'ADMIN'::user_role
                  AND u.id = ?
                """;
        List<AdminAccountSummaryResponse> rows = jdbcTemplate.query(
                sql,
                (rs, rowNum) -> mapSummaryRow(rs, currentAdminUserId),
                userId
        );
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.get(0));
    }

    private AdminAccountSummaryResponse mapSummaryRow(ResultSet rs, Long currentAdminUserId) throws SQLException {
        long userId = rs.getLong("user_id");
        Long createdBy = rs.getObject("created_by", Long.class);
        AdminActorRef creator = createdBy != null
                ? new AdminActorRef(createdBy, rs.getString("created_by_username"))
                : null;
        return new AdminAccountSummaryResponse(
                userId,
                rs.getString("username"),
                rs.getString("status"),
                rs.getBoolean("must_change_password"),
                rs.getBoolean("totp_enabled"),
                rs.getObject("created_at", OffsetDateTime.class),
                creator,
                rs.getObject("deleted_at", OffsetDateTime.class),
                currentAdminUserId != null && currentAdminUserId.longValue() == userId
        );
    }

    private String escapeLike(String input) {
        return input
                .replace("\\", "\\\\")
                .replace("%", "\\%")
                .replace("_", "\\_");
    }

    public record LockedAdminRow(
            Long userId,
            String status,
            Long credentialId,
            String username,
            OffsetDateTime deletedAt
    ) {
    }
}
