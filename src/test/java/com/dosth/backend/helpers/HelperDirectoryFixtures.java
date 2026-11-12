package com.dosth.backend.helpers;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import org.springframework.jdbc.core.JdbcTemplate;

/** Inserts test rows inside the caller's rollback-only test transaction. */
final class HelperDirectoryFixtures {

    private HelperDirectoryFixtures() {
    }

    static Fixture insert(JdbcTemplate jdbcTemplate) {
        String marker = "directory-fixture-" + UUID.randomUUID();
        Long approved = insertProfile(jdbcTemplate, marker + "-approved", "HELPER", "SUSPENDED",
                "APPROVED", "4.80", 126, "92.25", "2026-10-12T09:30:00+05:30",
                "2026-10-04T08:15:00Z");
        Long pending = insertProfile(jdbcTemplate, marker + "-pending", "HELPER", "ACTIVE",
                "PENDING_APPROVAL", "0.00", 0, "0.00", null,
                "2026-10-03T08:15:00Z");
        Long rejected = insertProfile(jdbcTemplate, marker + "-rejected", "HELPER", "ACTIVE",
                "REJECTED", "1.25", 2, "33.33", null,
                "2026-10-02T08:15:00Z");
        Long suspended = insertProfile(jdbcTemplate, marker + "-suspended", "HELPER", "ACTIVE",
                "SUSPENDED", "3.50", 4, "50.00", null,
                "2026-10-01T08:15:00Z");
        Long wrongRole = insertProfile(jdbcTemplate, marker + "-wrong-role", "CUSTOMER", "ACTIVE",
                "APPROVED", "5.00", 1, "100.00", null,
                "2026-10-05T08:15:00Z");
        return new Fixture(marker, approved, pending, rejected, suspended, wrongRole);
    }

    private static Long insertProfile(JdbcTemplate jdbcTemplate, String name, String role,
            String userStatus, String approvalStatus, String ratingAverage, int ratingCount,
            String acceptanceRate, String approvedAt, String createdAt) {
        String phone = "+91" + ThreadLocalRandom.current().nextLong(1_000_000_000L, 10_000_000_000L);
        Long userId = jdbcTemplate.queryForObject("""
                INSERT INTO users (phone, role, status)
                VALUES (?, CAST(? AS user_role), CAST(? AS user_status))
                RETURNING id
                """, Long.class, phone, role, userStatus);
        jdbcTemplate.update("""
                INSERT INTO helper_profiles (
                    user_id, full_name, approval_status, rating_average, rating_count,
                    acceptance_rate, approved_at, created_at, updated_at
                ) VALUES (
                    ?, ?, CAST(? AS helper_approval_status), ?, ?, ?, ?, ?, ?
                )
                """, userId, name, approvalStatus, new BigDecimal(ratingAverage), ratingCount,
                new BigDecimal(acceptanceRate),
                approvedAt == null ? null : OffsetDateTime.parse(approvedAt),
                OffsetDateTime.parse(createdAt), OffsetDateTime.parse(createdAt));
        return userId;
    }

    record Fixture(String marker, Long approvedId, Long pendingId, Long rejectedId,
            Long suspendedId, Long wrongRoleId) {
    }
}
