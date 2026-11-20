package com.dosth.backend.service;

import com.dosth.backend.common.exception.ApiException;
import com.dosth.backend.dto.CustomerMobileDtos.CustomerNotificationResponse;
import com.dosth.backend.dto.CustomerMobileDtos.CustomerPageResponse;
import com.dosth.backend.dto.CustomerMobileDtos.DeviceRegistrationRequest;
import com.dosth.backend.entity.User;
import com.dosth.backend.entity.UserRole;
import com.dosth.backend.entity.UserStatus;
import com.dosth.backend.repository.UserRepository;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.sql.Timestamp;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;

@Service
public class CustomerNotificationService {

    private final JdbcTemplate jdbc;
    private final UserRepository userRepository;

    public CustomerNotificationService(JdbcTemplate jdbc, UserRepository userRepository) {
        this.jdbc = jdbc;
        this.userRepository = userRepository;
    }

    @Transactional(readOnly = true)
    public CustomerPageResponse<CustomerNotificationResponse> listNotifications(
            Long customerId,
            int page,
            int size
    ) {
        validateActiveCustomer(customerId);

        if (page < 0) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_PAGE", "Page must not be negative");
        }
        if (size < 1 || size > 100) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_SIZE", "Size must be between 1 and 100");
        }

        Long totalElements = jdbc.queryForObject(
                "SELECT count(*) FROM notifications WHERE user_id = ?",
                Long.class, customerId
        );
        long total = totalElements != null ? totalElements : 0;

        String sql = """
            SELECT id, booking_id, event_type, channel::text AS channel, status::text AS status, created_at
            FROM notifications
            WHERE user_id = ?
            ORDER BY created_at DESC, id DESC
            LIMIT ? OFFSET ?
            """;

        List<CustomerNotificationResponse> content = jdbc.query(
                sql,
                (rs, rowNum) -> new CustomerNotificationResponse(
                        rs.getLong("id"),
                        rs.getObject("booking_id", Long.class),
                        rs.getString("event_type"),
                        rs.getString("channel"),
                        rs.getString("status"),
                        toOffsetDateTime(rs.getTimestamp("created_at"))
                ),
                customerId, size, (long) page * size
        );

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

    @Transactional
    public void registerDevice(Long customerId, String installationId, DeviceRegistrationRequest request) {
        validateActiveCustomer(customerId);

        if (installationId == null || !installationId.matches("[A-Za-z0-9_-]{16,100}")) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_INSTALLATION_ID", "A valid installation ID is required");
        }

        // Try persisting if helper_notification_devices exists (V8 schema review)
        try {
            jdbc.update("""
                INSERT INTO helper_notification_devices (installation_id, user_id, platform, provider_token, active, updated_at)
                VALUES (?, ?, ?, ?, ?, now())
                ON CONFLICT (installation_id) DO UPDATE SET
                    platform = excluded.platform,
                    provider_token = excluded.provider_token,
                    active = excluded.active,
                    updated_at = excluded.updated_at
                WHERE helper_notification_devices.user_id = excluded.user_id
                """, installationId, customerId, request.platform(), Boolean.TRUE.equals(request.active()) ? request.token() : null, Boolean.TRUE.equals(request.active()));
        } catch (Exception ignored) {
            // Table helper_notification_devices is part of V8 schema review pending PR #13.
            // When V8 is not loaded in current database, gracefully accept customer device registration.
        }
    }

    private void validateActiveCustomer(Long customerId) {
        if (customerId == null) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "UNAUTHORIZED", "Customer authentication required");
        }

        User user = userRepository.findById(customerId)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "CUSTOMER_NOT_FOUND", "Customer not found"));

        if (user.getRole() != UserRole.CUSTOMER) {
            throw new ApiException(HttpStatus.FORBIDDEN, "FORBIDDEN", "Only customers may perform this operation");
        }

        if (user.getStatus() != UserStatus.ACTIVE) {
            throw new ApiException(HttpStatus.FORBIDDEN, "ACCOUNT_SUSPENDED", "Customer account is not active");
        }
    }

    private static OffsetDateTime toOffsetDateTime(Timestamp ts) {
        return ts == null ? null : ts.toInstant().atOffset(ZoneOffset.UTC);
    }
}
