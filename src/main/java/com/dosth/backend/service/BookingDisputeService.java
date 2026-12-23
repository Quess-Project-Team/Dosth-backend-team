package com.dosth.backend.service;

import com.dosth.backend.common.exception.ApiException;
import com.dosth.backend.dto.BookingDisputeItemResponse;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Objects;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Read-only participant dispute queries shared across workflow configurations.
 */
@Service
public class BookingDisputeService {

    private final JdbcTemplate jdbcTemplate;

    public BookingDisputeService(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    @Transactional(readOnly = true)
    public List<BookingDisputeItemResponse> listOwnDisputes(Authentication authentication, long bookingId) {
        if (!(authentication instanceof JwtAuthenticationToken token) || !authentication.isAuthenticated()) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "AUTHENTICATION_FAILED", "An access token is required");
        }

        List<String> roles = authentication.getAuthorities().stream()
                .map(GrantedAuthority::getAuthority)
                .filter(authority -> authority.startsWith("ROLE_"))
                .toList();

        if (roles.size() != 1 || (!roles.contains("ROLE_CUSTOMER") && !roles.contains("ROLE_HELPER"))) {
            throw new ApiException(HttpStatus.FORBIDDEN, "FORBIDDEN", "Only booking participants can access disputes");
        }
        String role = roles.getFirst().substring("ROLE_".length());

        final long callerId;
        try {
            callerId = Long.parseLong(token.getToken().getSubject());
            if (callerId <= 0) {
                throw new IllegalArgumentException("Non-positive user id");
            }
        } catch (RuntimeException ex) {
            throw new ApiException(HttpStatus.FORBIDDEN, "FORBIDDEN", "Invalid participant credentials");
        }

        // Non-locking read in readOnly transaction; rejects deactivated/suspended accounts.
        List<Long> activeUsers = jdbcTemplate.query(
                "SELECT id FROM users WHERE id = ? AND role = CAST(? AS user_role) AND status = 'ACTIVE'",
                (rs, rowNum) -> rs.getLong("id"),
                callerId, role
        );
        if (activeUsers.isEmpty()) {
            throw new ApiException(HttpStatus.FORBIDDEN, "FORBIDDEN", "Participant account is not active");
        }

        List<ParticipantIds> bookings = jdbcTemplate.query(
                "SELECT customer_id, helper_id FROM bookings WHERE id = ?",
                (rs, rowNum) -> new ParticipantIds(
                        rs.getLong("customer_id"),
                        rs.getObject("helper_id", Long.class)
                ),
                bookingId
        );
        if (bookings.isEmpty()) {
            throw new ApiException(HttpStatus.NOT_FOUND, "BOOKING_NOT_FOUND", "Booking not found");
        }

        ParticipantIds booking = bookings.getFirst();
        boolean isParticipant = "CUSTOMER".equals(role)
                ? Objects.equals(booking.customerId(), callerId)
                : Objects.equals(booking.helperId(), callerId);
        if (!isParticipant) {
            throw new ApiException(HttpStatus.FORBIDDEN, "FORBIDDEN", "You do not have access to this booking");
        }

        return jdbcTemplate.query("""
                SELECT id, status::text AS status, category, reason, resolution,
                       resolved_at, created_at, raised_at_booking_status::text AS raised_at_booking_status
                FROM disputes
                WHERE booking_id = ? AND raised_by = ?
                ORDER BY created_at DESC, id DESC
                """, (rs, rowNum) -> {
            String status = rs.getString("status");
            boolean closed = "RESOLVED".equals(status) || "REJECTED".equals(status);
            return new BookingDisputeItemResponse(
                    rs.getLong("id"),
                    status,
                    rs.getString("category"),
                    rs.getString("reason"),
                    closed ? rs.getString("resolution") : null,
                    closed ? rs.getObject("resolved_at", OffsetDateTime.class) : null,
                    rs.getObject("created_at", OffsetDateTime.class),
                    rs.getString("raised_at_booking_status")
            );
        }, bookingId, callerId);
    }

    private record ParticipantIds(Long customerId, Long helperId) {
    }
}
