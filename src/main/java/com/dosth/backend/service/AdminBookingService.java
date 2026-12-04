package com.dosth.backend.service;

import com.dosth.backend.common.exception.ApiException;
import com.dosth.backend.dto.AdminBookingDetailResponse;
import com.dosth.backend.dto.AdminBookingListItemResponse;
import com.dosth.backend.dto.AdminBookingPageResponse;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class AdminBookingService {

    private static final ZoneId KOLKATA_ZONE = ZoneId.of("Asia/Kolkata");

    private static final Set<String> ALLOWED_BOOKING_STATUSES = Set.of(
            "SEARCHING", "ASSIGNED", "EN_ROUTE", "STARTED", "COMPLETED", "PAID", "CANCELLED", "NO_HELPER", "DISPUTED"
    );

    private static final Set<String> ALLOWED_BOOKING_TYPES = Set.of(
            "INSTANT", "SCHEDULED"
    );

    private static final Map<String, String> SORT_COLUMNS = Map.of(
            "createdat", "b.created_at",
            "scheduledat", "b.scheduled_at",
            "status", "b.status",
            "estimateamount", "b.estimate_amount"
    );

    private final JdbcTemplate jdbcTemplate;
    private final AuditMetadataRedactor redactor;
    private final ObjectMapper objectMapper;

    public AdminBookingService(JdbcTemplate jdbcTemplate, AuditMetadataRedactor redactor, ObjectMapper objectMapper) {
        this.jdbcTemplate = jdbcTemplate;
        this.redactor = redactor;
        this.objectMapper = objectMapper;
    }

    @Transactional(readOnly = true)
    public AdminBookingPageResponse listBookings(
            int page,
            int size,
            List<String> statuses,
            String bookingType,
            Long categoryId,
            Long customerId,
            Long helperId,
            LocalDate createdFrom,
            LocalDate createdTo,
            String q,
            String sortBy,
            String direction
    ) {
        if (page < 0) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_PARAMETER", "Page must be greater than or equal to 0");
        }
        if (size < 1 || size > 100) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_PARAMETER", "Size must be between 1 and 100");
        }

        if (statuses != null && !statuses.isEmpty()) {
            for (String s : statuses) {
                if (s != null && !ALLOWED_BOOKING_STATUSES.contains(s.trim().toUpperCase(Locale.ROOT))) {
                    throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_PARAMETER", "Invalid booking status: " + s);
                }
            }
        }

        if (bookingType != null && !bookingType.isBlank()) {
            if (!ALLOWED_BOOKING_TYPES.contains(bookingType.trim().toUpperCase(Locale.ROOT))) {
                throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_PARAMETER", "Invalid booking type: " + bookingType);
            }
        }

        if (createdFrom != null && createdTo != null) {
            if (createdFrom.isAfter(createdTo)) {
                throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_PARAMETER", "createdFrom must be on or before createdTo");
            }
            if (ChronoUnit.DAYS.between(createdFrom, createdTo) > 366) {
                throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_PARAMETER", "Date range must not exceed 366 days");
            }
        }

        String sortKey = sortBy != null ? sortBy.toLowerCase(Locale.ROOT).trim() : "createdat";
        if (!SORT_COLUMNS.containsKey(sortKey)) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_PARAMETER", "Invalid sortBy parameter: " + sortBy);
        }
        String sortColumn = SORT_COLUMNS.get(sortKey);
        String dir = "ASC".equalsIgnoreCase(direction) ? "ASC" : "DESC";

        StringBuilder whereClause = new StringBuilder(" WHERE 1=1 ");
        List<Object> params = new ArrayList<>();

        if (statuses != null && !statuses.isEmpty()) {
            List<String> validStatuses = statuses.stream()
                    .filter(s -> s != null && !s.isBlank())
                    .map(s -> s.trim().toUpperCase(Locale.ROOT))
                    .toList();
            if (!validStatuses.isEmpty()) {
                whereClause.append(" AND b.status IN (");
                for (int i = 0; i < validStatuses.size(); i++) {
                    if (i > 0) whereClause.append(", ");
                    whereClause.append("CAST(? AS booking_status)");
                    params.add(validStatuses.get(i));
                }
                whereClause.append(")");
            }
        }

        if (bookingType != null && !bookingType.isBlank()) {
            whereClause.append(" AND b.booking_type = CAST(? AS booking_type)");
            params.add(bookingType.trim().toUpperCase(Locale.ROOT));
        }

        if (categoryId != null) {
            whereClause.append(" AND b.category_id = ?");
            params.add(categoryId);
        }

        if (customerId != null) {
            whereClause.append(" AND b.customer_id = ?");
            params.add(customerId);
        }

        if (helperId != null) {
            whereClause.append(" AND b.helper_id = ?");
            params.add(helperId);
        }

        if (createdFrom != null) {
            whereClause.append(" AND b.created_at >= ?");
            params.add(createdFrom.atStartOfDay(KOLKATA_ZONE).toOffsetDateTime());
        }

        if (createdTo != null) {
            whereClause.append(" AND b.created_at < ?");
            params.add(createdTo.plusDays(1).atStartOfDay(KOLKATA_ZONE).toOffsetDateTime());
        }

        if (q != null && !q.isBlank()) {
            String trimmedQ = q.trim();
            Long parsedId = null;
            if (trimmedQ.matches("^\\d+$")) {
                try {
                    parsedId = Long.parseLong(trimmedQ);
                } catch (NumberFormatException ignored) {
                    parsedId = null;
                }
            }
            if (parsedId != null) {
                whereClause.append(" AND b.id = ?");
                params.add(parsedId);
            } else {
                String pattern = "%" + escapeLikeWildcards(trimmedQ.toLowerCase(Locale.ROOT)) + "%";
                whereClause.append("""
                     AND (
                        cp.full_name ILIKE ? OR
                        hp.full_name ILIKE ? OR
                        EXISTS (SELECT 1 FROM user_credentials uc WHERE uc.user_id = b.customer_id AND uc.username ILIKE ?) OR
                        EXISTS (SELECT 1 FROM user_credentials uh WHERE uh.user_id = b.helper_id AND uh.username ILIKE ?)
                    )
                    """);
                params.add(pattern);
                params.add(pattern);
                params.add(pattern);
                params.add(pattern);
            }
        }

        String countSql = """
            SELECT count(*)
            FROM bookings b
            JOIN categories c ON c.id = b.category_id
            JOIN users u_cust ON u_cust.id = b.customer_id
            LEFT JOIN customer_profiles cp ON cp.user_id = b.customer_id
            LEFT JOIN helper_profiles hp ON hp.user_id = b.helper_id
            """ + whereClause;

        Long totalElementsLong = jdbcTemplate.queryForObject(countSql, Long.class, params.toArray());
        long totalElements = totalElementsLong != null ? totalElementsLong : 0L;
        int totalPages = size > 0 ? (int) Math.ceil((double) totalElements / size) : 0;

        String dataSql = """
            SELECT b.id, b.status::text as status, b.booking_type::text as booking_type,
                   b.category_id, c.name as category_name,
                   b.customer_id, cp.full_name as customer_name,
                   b.helper_id, hp.full_name as helper_name,
                   b.scheduled_at, b.created_at, b.estimate_amount,
                   br.total_amount as final_amount,
                   (SELECT p.status::text FROM payments p WHERE p.booking_id = b.id ORDER BY p.created_at DESC, p.id DESC LIMIT 1) as payment_status,
                   EXISTS (SELECT 1 FROM disputes d WHERE d.booking_id = b.id AND d.status IN ('OPEN'::dispute_status, 'IN_REVIEW'::dispute_status)) as has_open_dispute
            FROM bookings b
            JOIN categories c ON c.id = b.category_id
            JOIN users u_cust ON u_cust.id = b.customer_id
            LEFT JOIN customer_profiles cp ON cp.user_id = b.customer_id
            LEFT JOIN helper_profiles hp ON hp.user_id = b.helper_id
            LEFT JOIN billing_records br ON br.booking_id = b.id
            """ + whereClause + " ORDER BY " + sortColumn + " " + dir + ", b.id " + dir + " LIMIT ? OFFSET ?";

        List<Object> queryParams = new ArrayList<>(params);
        queryParams.add(size);
        queryParams.add((long) page * size);

        List<AdminBookingListItemResponse> content = jdbcTemplate.query(dataSql, this::mapBookingListItem, queryParams.toArray());

        boolean first = page == 0;
        boolean last = page >= totalPages - 1 || totalPages == 0;

        return new AdminBookingPageResponse(content, page, size, totalElements, totalPages, first, last);
    }

    private AdminBookingListItemResponse mapBookingListItem(ResultSet rs, int rowNum) throws SQLException {
        Long id = rs.getLong("id");
        String status = rs.getString("status");
        String bookingType = rs.getString("booking_type");
        Long categoryId = rs.getLong("category_id");
        String categoryName = rs.getString("category_name");
        Long customerId = rs.getLong("customer_id");
        String customerName = rs.getString("customer_name");
        Long helperId = rs.getObject("helper_id", Long.class);
        String helperName = rs.getString("helper_name");
        OffsetDateTime scheduledAt = rs.getObject("scheduled_at", OffsetDateTime.class);
        OffsetDateTime createdAt = rs.getObject("created_at", OffsetDateTime.class);
        BigDecimal estimateAmount = rs.getBigDecimal("estimate_amount");
        BigDecimal finalAmount = rs.getBigDecimal("final_amount");
        String paymentStatus = rs.getString("payment_status");
        boolean hasOpenDispute = rs.getBoolean("has_open_dispute");

        return new AdminBookingListItemResponse(
                id,
                status,
                bookingType,
                new AdminBookingListItemResponse.CategorySummary(categoryId, categoryName),
                new AdminBookingListItemResponse.UserSummary(customerId, customerName),
                helperId != null ? new AdminBookingListItemResponse.UserSummary(helperId, helperName) : null,
                scheduledAt,
                createdAt,
                estimateAmount != null ? estimateAmount.setScale(2, RoundingMode.HALF_UP) : BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP),
                finalAmount != null ? finalAmount.setScale(2, RoundingMode.HALF_UP) : null,
                paymentStatus,
                hasOpenDispute
        );
    }

    @Transactional(readOnly = true)
    public AdminBookingDetailResponse getBookingDetail(Long id) {
        String bookingSql = """
            SELECT b.id, b.status::text as status, b.booking_type::text as booking_type,
                   b.category_id, c.name as category_name, b.address_text,
                   b.scheduled_at, b.estimated_hours, b.hourly_rate_snapshot,
                   b.minimum_hours_snapshot, b.commission_percent_snapshot, b.estimate_amount,
                   b.assigned_at, b.created_at, b.updated_at,
                   b.customer_id, b.helper_id
            FROM bookings b
            JOIN categories c ON c.id = b.category_id
            WHERE b.id = ?
            """;

        List<AdminBookingDetailResponse.BookingInfo> bookings = jdbcTemplate.query(bookingSql, (rs, rowNum) -> {
            return new AdminBookingDetailResponse.BookingInfo(
                    rs.getLong("id"),
                    rs.getString("status"),
                    rs.getString("booking_type"),
                    new AdminBookingDetailResponse.CategorySummary(rs.getLong("category_id"), rs.getString("category_name")),
                    rs.getString("address_text"),
                    rs.getObject("scheduled_at", OffsetDateTime.class),
                    rs.getBigDecimal("estimated_hours"),
                    rs.getBigDecimal("hourly_rate_snapshot"),
                    rs.getBigDecimal("minimum_hours_snapshot"),
                    rs.getBigDecimal("commission_percent_snapshot"),
                    rs.getBigDecimal("estimate_amount") != null ? rs.getBigDecimal("estimate_amount").setScale(2, RoundingMode.HALF_UP) : null,
                    rs.getObject("assigned_at", OffsetDateTime.class),
                    rs.getObject("created_at", OffsetDateTime.class),
                    rs.getObject("updated_at", OffsetDateTime.class)
            );
        }, id);

        if (bookings.isEmpty()) {
            throw new ApiException(HttpStatus.NOT_FOUND, "BOOKING_NOT_FOUND", "Booking not found with id: " + id);
        }
        AdminBookingDetailResponse.BookingInfo bookingInfo = bookings.get(0);

        // Fetch customer and helper IDs from query
        Map<String, Object> ids = jdbcTemplate.queryForMap(
                "SELECT customer_id, helper_id FROM bookings WHERE id = ?", id
        );
        Long customerId = (Long) ids.get("customer_id");
        Long helperId = (Long) ids.get("helper_id");

        // Customer details
        AdminBookingDetailResponse.CustomerInfo customerInfo = jdbcTemplate.queryForObject("""
            SELECT u.id, cp.full_name, u.phone
            FROM users u
            LEFT JOIN customer_profiles cp ON cp.user_id = u.id
            WHERE u.id = ?
            """, (rs, rowNum) -> {
            String phone = rs.getString("phone");
            return new AdminBookingDetailResponse.CustomerInfo(
                    rs.getLong("id"),
                    rs.getString("full_name"),
                    redactor.maskPhone(phone)
            );
        }, customerId);

        // Helper details
        AdminBookingDetailResponse.HelperInfo helperInfo = null;
        if (helperId != null) {
            helperInfo = jdbcTemplate.queryForObject("""
                SELECT u.id, hp.full_name, u.phone, hp.approval_status::text as approval_status
                FROM users u
                JOIN helper_profiles hp ON hp.user_id = u.id
                WHERE u.id = ?
                """, (rs, rowNum) -> {
                String phone = rs.getString("phone");
                return new AdminBookingDetailResponse.HelperInfo(
                        rs.getLong("id"),
                        rs.getString("full_name"),
                        redactor.maskPhone(phone),
                        rs.getString("approval_status")
                );
            }, helperId);
        }

        // Timeline (booking_events) oldest first, max 500
        String timelineSql = """
            SELECT be.id, be.event_type, be.actor_user_id, u.role::text as actor_role, be.occurred_at, be.payload
            FROM booking_events be
            LEFT JOIN users u ON u.id = be.actor_user_id
            WHERE be.booking_id = ?
            ORDER BY be.occurred_at ASC, be.id ASC
            LIMIT 500
            """;
        List<AdminBookingDetailResponse.TimelineEvent> timeline = jdbcTemplate.query(timelineSql, (rs, rowNum) -> {
            Long eventId = rs.getLong("id");
            String eventType = rs.getString("event_type");
            Long actorUserId = rs.getObject("actor_user_id", Long.class);
            String actorRole = rs.getString("actor_role");
            OffsetDateTime occurredAt = rs.getObject("occurred_at", OffsetDateTime.class);
            String rawPayload = rs.getString("payload");
            JsonNode payloadNode = redactor.redactJsonString(rawPayload);

            return new AdminBookingDetailResponse.TimelineEvent(
                    eventId,
                    eventType,
                    actorUserId != null ? new AdminBookingDetailResponse.ActorSummary(actorUserId, actorRole) : null,
                    occurredAt,
                    payloadNode
            );
        }, id);

        // Job session (started_at, ended_at, otp_verified, durationMinutes)
        String sessionSql = "SELECT started_at, ended_at, otp_verified_at FROM job_sessions WHERE booking_id = ?";
        List<AdminBookingDetailResponse.JobSessionDetail> sessions = jdbcTemplate.query(sessionSql, (rs, rowNum) -> {
            OffsetDateTime startedAt = rs.getObject("started_at", OffsetDateTime.class);
            OffsetDateTime endedAt = rs.getObject("ended_at", OffsetDateTime.class);
            OffsetDateTime otpVerifiedAt = rs.getObject("otp_verified_at", OffsetDateTime.class);
            Integer duration = (startedAt != null && endedAt != null) ? (int) ChronoUnit.MINUTES.between(startedAt, endedAt) : null;
            return new AdminBookingDetailResponse.JobSessionDetail(
                    startedAt,
                    endedAt,
                    otpVerifiedAt != null,
                    duration
            );
        }, id);
        AdminBookingDetailResponse.JobSessionDetail jobSession = sessions.isEmpty() ? null : sessions.get(0);

        // Bill (billing_records)
        String billSql = """
            SELECT actual_minutes, billable_minutes, hourly_rate_snapshot, minimum_hours_snapshot,
                   subtotal_amount, commission_percent_snapshot, commission_amount, total_amount, calculated_at
            FROM billing_records
            WHERE booking_id = ?
            """;
        List<AdminBookingDetailResponse.BillDetail> bills = jdbcTemplate.query(billSql, (rs, rowNum) -> {
            return new AdminBookingDetailResponse.BillDetail(
                    rs.getInt("actual_minutes"),
                    rs.getInt("billable_minutes"),
                    rs.getBigDecimal("hourly_rate_snapshot"),
                    rs.getBigDecimal("minimum_hours_snapshot"),
                    rs.getBigDecimal("subtotal_amount") != null ? rs.getBigDecimal("subtotal_amount").setScale(2, RoundingMode.HALF_UP) : null,
                    rs.getBigDecimal("commission_percent_snapshot"),
                    rs.getBigDecimal("commission_amount") != null ? rs.getBigDecimal("commission_amount").setScale(2, RoundingMode.HALF_UP) : null,
                    rs.getBigDecimal("total_amount") != null ? rs.getBigDecimal("total_amount").setScale(2, RoundingMode.HALF_UP) : null,
                    rs.getObject("calculated_at", OffsetDateTime.class)
            );
        }, id);
        AdminBookingDetailResponse.BillDetail bill = bills.isEmpty() ? null : bills.get(0);

        // Payments
        String paymentSql = """
            SELECT id, status::text as status, amount, currency, provider, gateway_order_id, gateway_payment_id,
                   method, paid_at, fee_amount, fee_tax_amount, failure_reason
            FROM payments
            WHERE booking_id = ?
            ORDER BY created_at ASC, id ASC
            """;
        List<AdminBookingDetailResponse.PaymentAttempt> payments = jdbcTemplate.query(paymentSql, (rs, rowNum) -> {
            return new AdminBookingDetailResponse.PaymentAttempt(
                    rs.getLong("id"),
                    rs.getString("status"),
                    rs.getBigDecimal("amount") != null ? rs.getBigDecimal("amount").setScale(2, RoundingMode.HALF_UP) : null,
                    rs.getString("currency"),
                    rs.getString("provider"),
                    rs.getString("gateway_order_id"),
                    rs.getString("gateway_payment_id"),
                    rs.getString("method"),
                    rs.getObject("paid_at", OffsetDateTime.class),
                    rs.getBigDecimal("fee_amount") != null ? rs.getBigDecimal("fee_amount").setScale(2, RoundingMode.HALF_UP) : null,
                    rs.getBigDecimal("fee_tax_amount") != null ? rs.getBigDecimal("fee_tax_amount").setScale(2, RoundingMode.HALF_UP) : null,
                    rs.getString("failure_reason")
            );
        }, id);

        // Ledger
        String ledgerSql = """
            SELECT id, payment_id, entry_type, beneficiary, amount, created_at
            FROM ledger_entries
            WHERE booking_id = ?
            ORDER BY id ASC
            """;
        List<AdminBookingDetailResponse.LedgerItem> ledger = jdbcTemplate.query(ledgerSql, (rs, rowNum) -> {
            return new AdminBookingDetailResponse.LedgerItem(
                    rs.getLong("id"),
                    rs.getLong("payment_id"),
                    rs.getString("entry_type"),
                    rs.getString("beneficiary"),
                    rs.getBigDecimal("amount") != null ? rs.getBigDecimal("amount").setScale(2, RoundingMode.HALF_UP) : null,
                    rs.getObject("created_at", OffsetDateTime.class)
            );
        }, id);

        // Ratings
        String ratingSql = """
            SELECT id, from_user_id, to_user_id, score, comment, helper_reply, helper_replied_at, created_at
            FROM ratings
            WHERE booking_id = ?
            ORDER BY id ASC
            """;
        List<AdminBookingDetailResponse.RatingItem> ratings = jdbcTemplate.query(ratingSql, (rs, rowNum) -> {
            return new AdminBookingDetailResponse.RatingItem(
                    rs.getLong("id"),
                    rs.getLong("from_user_id"),
                    rs.getLong("to_user_id"),
                    rs.getInt("score"),
                    rs.getString("comment"),
                    rs.getString("helper_reply"),
                    rs.getObject("helper_replied_at", OffsetDateTime.class),
                    rs.getObject("created_at", OffsetDateTime.class)
            );
        }, id);

        // Disputes
        String disputeSql = """
            SELECT id, status::text as status, raised_by, reason, resolution, resolved_by, resolved_at, created_at
            FROM disputes
            WHERE booking_id = ?
            ORDER BY id ASC
            """;
        List<AdminBookingDetailResponse.DisputeSummary> disputes = jdbcTemplate.query(disputeSql, (rs, rowNum) -> {
            return new AdminBookingDetailResponse.DisputeSummary(
                    rs.getLong("id"),
                    rs.getString("status"),
                    rs.getLong("raised_by"),
                    rs.getString("reason"),
                    rs.getString("resolution"),
                    rs.getObject("resolved_by", Long.class),
                    rs.getObject("resolved_at", OffsetDateTime.class),
                    rs.getObject("created_at", OffsetDateTime.class)
            );
        }, id);

        return new AdminBookingDetailResponse(
                bookingInfo,
                customerInfo,
                helperInfo,
                timeline,
                jobSession,
                bill,
                payments,
                ledger,
                ratings,
                disputes
        );
    }

    private String escapeLikeWildcards(String input) {
        if (input == null) return "";
        return input.replace("\\", "\\\\")
                    .replace("%", "\\%")
                    .replace("_", "\\_");
    }
}
