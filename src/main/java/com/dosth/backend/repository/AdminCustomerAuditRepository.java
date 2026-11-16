package com.dosth.backend.repository;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import com.dosth.backend.entity.UserStatus;

@Repository
public class AdminCustomerAuditRepository {

    private final JdbcTemplate jdbcTemplate;

    public AdminCustomerAuditRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public void recordProfileUpdate(Long adminId, Long customerId) {
        record(
                adminId,
                customerId,
                "ADMIN_CUSTOMER_PROFILE_UPDATED",
                "{\"fields\":[\"fullName\"]}"
        );
    }

    public void recordStatusChange(
            Long adminId,
            Long customerId,
            UserStatus previousStatus,
            UserStatus newStatus
    ) {
        String metadata = "{\"fromStatus\":\"" + previousStatus.name()
                + "\",\"toStatus\":\"" + newStatus.name() + "\"}";
        record(adminId, customerId, "ADMIN_CUSTOMER_STATUS_CHANGED", metadata);
    }

    private void record(Long adminId, Long customerId, String action, String metadata) {
        jdbcTemplate.update(
                """
                    INSERT INTO audit_logs (actor_user_id, action, entity_type, entity_id, metadata)
                    VALUES (?, ?, 'users', ?, CAST(? AS jsonb))
                    """,
                adminId,
                action,
                customerId,
                metadata
        );
    }
}
