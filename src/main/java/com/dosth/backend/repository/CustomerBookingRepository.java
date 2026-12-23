package com.dosth.backend.repository;

import com.dosth.backend.common.exception.ApiException;
import com.dosth.backend.dto.CustomerMobileDtos.BookingTrackingResponse;
import com.dosth.backend.dto.CustomerMobileDtos.CustomerBookingDetailResponse;
import com.dosth.backend.dto.CustomerMobileDtos.CustomerJobSessionResponse;
import com.dosth.backend.dto.CustomerMobileDtos.CustomerPageResponse;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Repository;

import java.math.BigDecimal;
import java.sql.*;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.*;

@Repository
public class CustomerBookingRepository {

    private static final String SELECT_BASE = """
        SELECT NULL::jsonb AS dynamic_pricing,b.id, b.customer_id, b.helper_id, hp.full_name AS helper_name, u_helper.phone AS helper_phone,
               b.category_id, c.name AS category_name, b.booking_type::text AS booking_type,
               b.status::text AS status, b.address_text,
               ST_Y(b.service_location::geometry) AS latitude,
               ST_X(b.service_location::geometry) AS longitude,
               b.scheduled_at, b.estimated_hours, b.hourly_rate_snapshot, b.estimate_amount,
               s.started_at, s.ended_at, b.created_at
        FROM bookings b
        JOIN categories c ON c.id = b.category_id
        LEFT JOIN helper_profiles hp ON hp.user_id = b.helper_id
        LEFT JOIN users u_helper ON u_helper.id = b.helper_id
        LEFT JOIN job_sessions s ON s.booking_id = b.id
        """;

    private final JdbcTemplate jdbc;
    @org.springframework.beans.factory.annotation.Autowired(required=false) private com.dosth.backend.dynamic.DynamicBookingDetails dynamic;
    private final com.dosth.backend.service.BookingCancellationCleanup cancellationCleanup;

    public CustomerBookingRepository(JdbcTemplate jdbc,com.dosth.backend.service.BookingCancellationCleanup cancellationCleanup) {
        this.jdbc = jdbc;
        this.cancellationCleanup=cancellationCleanup;
    }

    public long insertBooking(
            Long customerId,
            Long categoryId,
            String bookingType,
            String addressText,
            BigDecimal latitude,
            BigDecimal longitude,
            OffsetDateTime scheduledAt,
            BigDecimal estimatedHours,
            BigDecimal hourlyRate,
            BigDecimal minimumHours,
            BigDecimal commissionPercent,
            BigDecimal estimateAmount,
            List<Long> taskIds
    ) {
        String insertBookingSql = """
            INSERT INTO bookings (
                customer_id, category_id, booking_type, status, address_text,
                service_location, scheduled_at, estimated_hours,
                hourly_rate_snapshot, minimum_hours_snapshot, commission_percent_snapshot,
                estimate_amount, created_at, updated_at
            ) VALUES (
                ?, ?, ?::booking_type, 'SEARCHING'::booking_status, ?,
                ST_SetSRID(ST_MakePoint(?, ?), 4326)::geography, ?, ?,
                ?, ?, ?,
                ?, now(), now()
            ) RETURNING id
            """;

        Long bookingId = jdbc.queryForObject(
                insertBookingSql,
                Long.class,
                customerId,
                categoryId,
                bookingType,
                addressText,
                longitude.doubleValue(),
                latitude.doubleValue(),
                scheduledAt,
                estimatedHours,
                hourlyRate,
                minimumHours,
                commissionPercent,
                estimateAmount
        );

        if (bookingId == null) {
            throw new ApiException(HttpStatus.INTERNAL_SERVER_ERROR, "BOOKING_FAILED", "Failed to create booking");
        }

        // Insert booking items
        if (taskIds != null && !taskIds.isEmpty()) {
            for (Long taskId : taskIds) {
                jdbc.update(
                        "INSERT INTO booking_items (booking_id, task_id, quantity, created_at) VALUES (?, ?, 1, now())",
                        bookingId, taskId
                );
            }
        }

        // Record booking event & audit
        jdbc.update(
                "INSERT INTO booking_events (booking_id, actor_user_id, event_type, occurred_at) VALUES (?, ?, 'booking.created', now())",
                bookingId, customerId
        );
        jdbc.update(
                "INSERT INTO audit_logs (actor_user_id, action, entity_type, entity_id, created_at) VALUES (?, 'CUSTOMER_BOOKING_CREATED', 'bookings', ?, now())",
                customerId, bookingId
        );

        return bookingId;
    }

    public Optional<CustomerBookingDetailResponse> findById(long bookingId) {
        String sql = select() + " WHERE b.id = ?";
        return jdbc.query(sql, this::mapBookingDetail, bookingId).stream().findFirst();
    }

    public boolean lockCustomerForShare(long customerId) {
        return !jdbc.query(
                "SELECT id FROM users WHERE id = ? AND role = 'CUSTOMER' AND status = 'ACTIVE' FOR SHARE",
                (rs, rowNum) -> rs.getLong("id"),
                customerId
        ).isEmpty();
    }

    public Optional<CustomerBookingDetailResponse> findByIdForUpdate(long bookingId) {
        String sql = select() + " WHERE b.id = ? FOR UPDATE OF b";
        return jdbc.query(sql, this::mapBookingDetail, bookingId).stream().findFirst();
    }

    public CustomerPageResponse<CustomerBookingDetailResponse> listCustomerBookings(
            Long customerId,
            String state,
            int page,
            int size
    ) {
        StringBuilder filter = new StringBuilder(" WHERE b.customer_id = ? ");
        List<Object> params = new ArrayList<>();
        params.add(customerId);

        if (state != null && !state.isBlank()) {
            if ("ACTIVE".equalsIgnoreCase(state.trim())) {
                filter.append(" AND b.status::text IN ('SEARCHING', 'ASSIGNED', 'EN_ROUTE', 'STARTED') ");
            } else if ("HISTORY".equalsIgnoreCase(state.trim())) {
                filter.append(" AND b.status::text IN ('COMPLETED', 'PAID', 'CANCELLED', 'NO_HELPER') ");
            }
        }

        String countSql = "SELECT count(*) FROM bookings b " + filter;
        Long totalElements = jdbc.queryForObject(countSql, Long.class, params.toArray());
        long total = totalElements != null ? totalElements : 0;

        String selectSql = select() + filter + " ORDER BY b.created_at DESC, b.id DESC LIMIT ? OFFSET ?";
        params.add(size);
        params.add((long) page * size);

        List<CustomerBookingDetailResponse> content = jdbc.query(selectSql, this::mapBookingDetail, params.toArray());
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

    public void cancelBooking(long bookingId, long customerId, String reason) {
        var current=jdbc.queryForList("SELECT status::text,helper_id FROM bookings WHERE id=? AND customer_id=? FOR UPDATE",bookingId,customerId);
        if(current.isEmpty())throw new ApiException(HttpStatus.NOT_FOUND,"BOOKING_NOT_FOUND","Booking not found");
        if("CANCELLED".equals(current.getFirst().get("status")))return;
        if(Boolean.TRUE.equals(jdbc.queryForObject("""
            SELECT EXISTS(SELECT 1 FROM billing_records WHERE booking_id=?)
                OR EXISTS(SELECT 1 FROM payments WHERE booking_id=?) OR EXISTS(SELECT 1 FROM ledger_entries WHERE booking_id=?)
                OR EXISTS(SELECT 1 FROM job_sessions WHERE booking_id=? AND (otp_verified_at IS NOT NULL OR started_at IS NOT NULL OR ended_at IS NOT NULL))
            """,Boolean.class,bookingId,bookingId,bookingId,bookingId)))
            throw new ApiException(HttpStatus.CONFLICT,"CANCELLATION_POLICY_REQUIRED","Financial records or service commencement prevent normal cancellation");
        int updated = jdbc.update(
                "UPDATE bookings SET status = 'CANCELLED'::booking_status, updated_at = now() WHERE id = ? AND customer_id = ? AND status::text IN ('SEARCHING', 'ASSIGNED')",
                bookingId, customerId
        );

        if (updated != 1) {
            throw new ApiException(HttpStatus.CONFLICT, "CANNOT_CANCEL", "Booking is not eligible for cancellation");
        }

        jdbc.update(
                "INSERT INTO cancellations (booking_id, cancelled_by, reason, fee_amount, cancelled_at) VALUES (?, ?, ?, 0.00, now())",
                bookingId, customerId, reason != null ? reason.trim() : "Cancelled by customer"
        );
        jdbc.update(
                "INSERT INTO booking_events (booking_id, actor_user_id, event_type, occurred_at) VALUES (?, ?, 'booking.cancelled', now())",
                bookingId, customerId
        );
        jdbc.update(
                "INSERT INTO audit_logs (actor_user_id, action, entity_type, entity_id, created_at) VALUES (?, 'CUSTOMER_BOOKING_CANCELLED', 'bookings', ?, now())",
                customerId, bookingId
        );
        Instant now=Instant.now();cancellationCleanup.apply(bookingId,now);
        Object helper=current.getFirst().get("helper_id");
        cancellationCleanup.notifyParticipants(bookingId,customerId,helper==null?null:((Number)helper).longValue(),now);
    }

    public Optional<BookingTrackingResponse> getTracking(long bookingId, long customerId) {
        String sql = """
            SELECT b.id AS booking_id, b.status::text AS status,
                   b.helper_id, hp.full_name AS helper_name,
                   ST_Y(hl.location::geometry) AS helper_latitude,
                   ST_X(hl.location::geometry) AS helper_longitude,
                   hl.updated_at AS last_location_at
            FROM bookings b
            LEFT JOIN helper_profiles hp ON hp.user_id = b.helper_id
            LEFT JOIN helper_locations hl ON hl.helper_id = b.helper_id
            WHERE b.id = ? AND b.customer_id = ?
            """;

        return jdbc.query(sql, (rs, rowNum) -> new BookingTrackingResponse(
                rs.getLong("booking_id"),
                rs.getString("status"),
                rs.getObject("helper_id", Long.class),
                rs.getString("helper_name"),
                rs.getObject("helper_latitude") != null ? rs.getDouble("helper_latitude") : null,
                rs.getObject("helper_longitude") != null ? rs.getDouble("helper_longitude") : null,
                toOffsetDateTime(rs.getTimestamp("last_location_at"))
        ), bookingId, customerId).stream().findFirst();
    }

    public Optional<CustomerJobSessionResponse> getSession(long bookingId, long customerId) {
        String sql = """
            SELECT b.id AS booking_id, b.status::text AS status,
                   s.started_at, s.ended_at
            FROM bookings b
            LEFT JOIN job_sessions s ON s.booking_id = b.id
            WHERE b.id = ? AND b.customer_id = ?
            """;

        return jdbc.query(sql, (rs, rowNum) -> {
            OffsetDateTime started = toOffsetDateTime(rs.getTimestamp("started_at"));
            OffsetDateTime ended = toOffsetDateTime(rs.getTimestamp("ended_at"));
            Long elapsedMinutes = null;
            if (started != null) {
                Instant endInstant = ended != null ? ended.toInstant() : Instant.now();
                elapsedMinutes = Duration.between(started.toInstant(), endInstant).toMinutes();
            }

            return new CustomerJobSessionResponse(
                    rs.getLong("booking_id"),
                    rs.getString("status"),
                    started,
                    ended,
                    elapsedMinutes
            );
        }, bookingId, customerId).stream().findFirst();
    }

    public boolean hasActiveDispute(long bookingId, long raisedBy) {
        return Boolean.TRUE.equals(jdbc.queryForObject(
                "SELECT EXISTS(SELECT 1 FROM disputes WHERE booking_id = ? AND raised_by = ? AND status IN ('OPEN'::dispute_status, 'IN_REVIEW'::dispute_status))",
                Boolean.class, bookingId, raisedBy
        ));
    }

    public void insertDispute(long bookingId, long customerId, String category, String bookingStatus, String description) {
        jdbc.update(
                """
                INSERT INTO disputes (booking_id, raised_by, status, category, reason, raised_at_booking_status, created_at, updated_at)
                VALUES (?, ?, 'OPEN'::dispute_status, ?, ?, ?::booking_status, now(), now())
                """,
                bookingId, customerId, category, description.trim(), bookingStatus
        );
        jdbc.update(
                "INSERT INTO booking_events (booking_id, actor_user_id, event_type, occurred_at) VALUES (?, ?, 'dispute.created', now())",
                bookingId, customerId
        );
    }

    public boolean hasRating(long bookingId, long customerId) {
        return Boolean.TRUE.equals(jdbc.queryForObject(
                "SELECT EXISTS(SELECT 1 FROM ratings WHERE booking_id = ? AND from_user_id = ?)",
                Boolean.class, bookingId, customerId
        ));
    }

    public void insertRating(long bookingId, long customerId, long helperId, int score, String comment) {
        jdbc.update(
                "INSERT INTO ratings (booking_id, from_user_id, to_user_id, score, comment, created_at) VALUES (?, ?, ?, ?, ?, now())",
                bookingId, customerId, helperId, score, comment != null ? comment.trim() : null
        );

        // Update helper rating average and count
        jdbc.update("""
            UPDATE helper_profiles
            SET rating_count = rating_count + 1,
                rating_average = (
                    SELECT ROUND(AVG(score), 2)
                    FROM ratings
                    WHERE to_user_id = ? AND is_hidden = false
                ),
                updated_at = now()
            WHERE user_id = ?
            """, helperId, helperId);
    }

    private String select(){return dynamic==null?SELECT_BASE:SELECT_BASE.replace("NULL::jsonb AS dynamic_pricing",dynamic.projection()+" AS dynamic_pricing");}

    private CustomerBookingDetailResponse mapBookingDetail(ResultSet rs, int rowNum) throws SQLException {
        return new CustomerBookingDetailResponse(
                rs.getLong("id"),
                rs.getLong("customer_id"),
                rs.getObject("helper_id", Long.class),
                rs.getString("helper_name"),
                rs.getString("helper_phone"),
                rs.getLong("category_id"),
                rs.getString("category_name"),
                rs.getString("booking_type"),
                rs.getString("status"),
                rs.getString("address_text"),
                rs.getObject("latitude") != null ? rs.getDouble("latitude") : null,
                rs.getObject("longitude") != null ? rs.getDouble("longitude") : null,
                toOffsetDateTime(rs.getTimestamp("scheduled_at")),
                rs.getBigDecimal("estimated_hours"),
                rs.getBigDecimal("hourly_rate_snapshot"),
                rs.getBigDecimal("estimate_amount"),
                toOffsetDateTime(rs.getTimestamp("started_at")),
                toOffsetDateTime(rs.getTimestamp("ended_at")),
                toOffsetDateTime(rs.getTimestamp("created_at")),
                dynamic==null?null:dynamic.parse(rs.getString("dynamic_pricing"))
        );
    }

    private static OffsetDateTime toOffsetDateTime(Timestamp ts) {
        return ts == null ? null : ts.toInstant().atOffset(ZoneOffset.UTC);
    }
}
