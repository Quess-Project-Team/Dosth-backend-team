package com.dosth.backend.repository;

import java.time.OffsetDateTime;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** Small, parameterized SQL operations for privileged helper changes. */
@Repository
public class HelperManagementRepository {

    private final JdbcTemplate jdbcTemplate;

    public HelperManagementRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public Optional<LockedHelper> lockHelper(Long id) {
        return jdbcTemplate.query("""
                SELECT h.full_name, h.photo_object_key, u.status::text, h.approval_status::text
                FROM helper_profiles h
                JOIN users u ON u.id = h.user_id
                WHERE h.user_id = ? AND u.role = 'HELPER'
                FOR UPDATE OF h, u
                """, resultSet -> resultSet.next()
                        ? Optional.of(new LockedHelper(resultSet.getString(1),
                                resultSet.getString(2), resultSet.getString(3),
                                resultSet.getString(4)))
                        : Optional.empty(), id);
    }

    public void updateProfile(Long id, String fullName, OffsetDateTime updatedAt) {
        jdbcTemplate.update("""
                UPDATE helper_profiles
                SET full_name = ?, updated_at = ?
                WHERE user_id = ?
                """, fullName, updatedAt, id);
    }

    public boolean hasActiveBooking(Long helperId) {
        return Boolean.TRUE.equals(jdbcTemplate.queryForObject("""
                SELECT EXISTS (
                    SELECT 1 FROM bookings
                    WHERE helper_id = ?
                      AND status IN ('SEARCHING', 'ASSIGNED', 'EN_ROUTE', 'STARTED')
                )
                """, Boolean.class, helperId));
    }

    public void deactivateAccount(Long helperId, OffsetDateTime updatedAt) {
        jdbcTemplate.update("""
                UPDATE users SET status = 'DEACTIVATED', updated_at = ?
                WHERE id = ?
                """, updatedAt, helperId);
    }

    public void reactivateAccount(Long helperId, OffsetDateTime updatedAt) {
        jdbcTemplate.update("""
                UPDATE users SET status = 'ACTIVE', updated_at = ?
                WHERE id = ?
                """, updatedAt, helperId);
    }

    public void recordAudit(Long actorUserId, String action, Long helperId) {
        jdbcTemplate.update("""
                INSERT INTO audit_logs (actor_user_id, action, entity_type, entity_id)
                VALUES (?, ?, 'HELPER', ?)
                """, actorUserId, action, helperId);
    }

    public record LockedHelper(String fullName, String photoObjectKey, String accountStatus,
            String approvalStatus) {
        public LockedHelper(String fullName, String photoObjectKey, String accountStatus) {
            this(fullName, photoObjectKey, accountStatus, null);
        }
    }
}
