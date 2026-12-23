package com.dosth.backend.service;

import com.dosth.backend.common.exception.ApiException;
import com.dosth.backend.dto.AdminBookingDetailResponse;
import com.dosth.backend.dto.AdminDisputeDetailResponse;
import com.dosth.backend.dto.AdminDisputeListItemResponse;
import com.dosth.backend.dto.AdminDisputePageResponse;
import com.dosth.backend.dto.AdminUpdateDisputeRequest;
import com.dosth.backend.dto.AdminUpdateDisputeResponse;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class AdminDisputeService {

    private static final ZoneId KOLKATA_ZONE = ZoneId.of("Asia/Kolkata");

    private static final Set<String> ALLOWED_DISPUTE_STATUSES = Set.of(
            "OPEN", "IN_REVIEW", "RESOLVED", "REJECTED"
    );

    private static final Set<String> ALLOWED_ROLES = Set.of("CUSTOMER", "HELPER");

    private static final Map<String, String> SORT_COLUMNS = Map.of(
            "createdat", "d.created_at",
            "updatedat", "COALESCE(d.resolved_at, d.created_at)",
            "status", "d.status"
    );

    private final JdbcTemplate jdbcTemplate;
    private final AdminAuditLogService auditLogService;
    private final AdminBookingService adminBookingService;

    public AdminDisputeService(
            JdbcTemplate jdbcTemplate,
            AdminAuditLogService auditLogService,
            AdminBookingService adminBookingService
    ) {
        this.jdbcTemplate = jdbcTemplate;
        this.auditLogService = auditLogService;
        this.adminBookingService = adminBookingService;
    }

    @Transactional(readOnly = true)
    public AdminDisputePageResponse listDisputes(
            int page,
            int size,
            List<String> statuses,
            String raisedByRole,
            Long bookingId,
            LocalDate createdFrom,
            LocalDate createdTo,
            String sortBy,
            String direction
    ) {
        return listDisputes(page, size, statuses, raisedByRole, null, bookingId, createdFrom, createdTo, sortBy, direction);
    }

    @Transactional(readOnly = true)
    public AdminDisputePageResponse listDisputes(
            int page,
            int size,
            List<String> statuses,
            String raisedByRole,
            String category,
            Long bookingId,
            LocalDate createdFrom,
            LocalDate createdTo,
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
                if (s != null && !ALLOWED_DISPUTE_STATUSES.contains(s.trim().toUpperCase(Locale.ROOT))) {
                    throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_PARAMETER", "Invalid dispute status: " + s);
                }
            }
        }

        if (raisedByRole != null && !raisedByRole.isBlank()) {
            if (!ALLOWED_ROLES.contains(raisedByRole.trim().toUpperCase(Locale.ROOT))) {
                throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_PARAMETER", "Invalid raisedByRole: " + raisedByRole);
            }
        }
        String normalizedCategory = DisputeRules.normalizeFilterCategory(category);

        if (createdFrom != null && createdTo != null) {
            if (createdFrom.isAfter(createdTo)) {
                throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_PARAMETER", "createdFrom must be on or before createdTo");
            }
            if (ChronoUnit.DAYS.between(createdFrom, createdTo) > 366) {
                throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_PARAMETER", "Date range must not exceed 366 days");
            }
        }

        String sortKey = sortBy != null && !sortBy.isBlank()
                ? sortBy.trim().toLowerCase(Locale.ROOT)
                : "createdat";
        if (!SORT_COLUMNS.containsKey(sortKey)) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_PARAMETER", "Invalid sortBy parameter: " + sortBy);
        }
        String sortColumn = SORT_COLUMNS.get(sortKey);
        String dir = "ASC".equalsIgnoreCase(direction) ? "ASC" : "DESC";

        // Base where clause without status for computing global statusCounts
        StringBuilder baseWhere = new StringBuilder(" WHERE 1=1 ");
        List<Object> baseParams = new ArrayList<>();

        if (raisedByRole != null && !raisedByRole.isBlank()) {
            baseWhere.append(" AND u.role = CAST(? AS user_role)");
            baseParams.add(raisedByRole.trim().toUpperCase(Locale.ROOT));
        }
        if (normalizedCategory != null) {
            baseWhere.append(" AND d.category = ?");
            baseParams.add(normalizedCategory);
        }
        if (bookingId != null) {
            baseWhere.append(" AND d.booking_id = ?");
            baseParams.add(bookingId);
        }
        if (createdFrom != null) {
            baseWhere.append(" AND d.created_at >= ?");
            baseParams.add(createdFrom.atStartOfDay(KOLKATA_ZONE).toOffsetDateTime());
        }
        if (createdTo != null) {
            baseWhere.append(" AND d.created_at < ?");
            baseParams.add(createdTo.plusDays(1).atStartOfDay(KOLKATA_ZONE).toOffsetDateTime());
        }

        // Status counts map
        Map<String, Long> statusCounts = new LinkedHashMap<>();
        for (String s : List.of("OPEN", "IN_REVIEW", "RESOLVED", "REJECTED")) {
            statusCounts.put(s, 0L);
        }

        String countSql = """
            SELECT d.status::text as status, count(*) as cnt
            FROM disputes d
            JOIN users u ON u.id = d.raised_by
            """ + baseWhere + " GROUP BY d.status";

        jdbcTemplate.query(countSql, rs -> {
            String s = rs.getString("status");
            if (s != null && statusCounts.containsKey(s)) {
                statusCounts.put(s, rs.getLong("cnt"));
            }
        }, baseParams.toArray());

        // Full where clause with status
        StringBuilder whereClause = new StringBuilder(baseWhere);
        List<Object> queryParams = new ArrayList<>(baseParams);

        if (statuses != null && !statuses.isEmpty()) {
            List<String> validStatuses = statuses.stream()
                    .filter(s -> s != null && !s.isBlank())
                    .map(s -> s.trim().toUpperCase(Locale.ROOT))
                    .toList();
            if (!validStatuses.isEmpty()) {
                whereClause.append(" AND d.status IN (");
                for (int i = 0; i < validStatuses.size(); i++) {
                    if (i > 0) whereClause.append(", ");
                    whereClause.append("CAST(? AS dispute_status)");
                    queryParams.add(validStatuses.get(i));
                }
                whereClause.append(")");
            }
        }

        String totalCountSql = """
            SELECT count(*)
            FROM disputes d
            JOIN bookings b ON b.id = d.booking_id
            JOIN categories c ON c.id = b.category_id
            JOIN users u ON u.id = d.raised_by
            """ + whereClause;

        Long totalLong = jdbcTemplate.queryForObject(totalCountSql, Long.class, queryParams.toArray());
        long totalElements = totalLong != null ? totalLong : 0L;
        int totalPages = size > 0 ? (int) Math.ceil((double) totalElements / size) : 0;

        String dataSql = """
            SELECT d.id, d.booking_id, d.status::text as status, d.raised_by, u.role::text as raised_by_role,
                   COALESCE(cp.full_name, hp.full_name) as raised_by_name,
                   d.reason, d.created_at, d.resolved_at,
                   b.status::text as booking_status, c.name as category_name,
                   d.category, d.raised_at_booking_status::text as raised_at_booking_status
            FROM disputes d
            JOIN bookings b ON b.id = d.booking_id
            JOIN categories c ON c.id = b.category_id
            JOIN users u ON u.id = d.raised_by
            LEFT JOIN customer_profiles cp ON cp.user_id = d.raised_by
            LEFT JOIN helper_profiles hp ON hp.user_id = d.raised_by
            """ + whereClause + " ORDER BY " + sortColumn + " " + dir + ", d.id " + dir + " LIMIT ? OFFSET ?";

        List<Object> finalParams = new ArrayList<>(queryParams);
        finalParams.add(size);
        finalParams.add((long) page * size);

        List<AdminDisputeListItemResponse> content = jdbcTemplate.query(dataSql, this::mapDisputeListItem, finalParams.toArray());

        boolean first = page == 0;
        boolean last = page >= totalPages - 1 || totalPages == 0;

        return new AdminDisputePageResponse(content, page, size, totalElements, totalPages, first, last, statusCounts);
    }

    private AdminDisputeListItemResponse mapDisputeListItem(ResultSet rs, int rowNum) throws SQLException {
        Long id = rs.getLong("id");
        Long bookingId = rs.getLong("booking_id");
        String status = rs.getString("status");
        Long raisedById = rs.getLong("raised_by");
        String raisedByRole = rs.getString("raised_by_role");
        String raisedByName = rs.getString("raised_by_name");
        String reason = rs.getString("reason");
        OffsetDateTime createdAt = rs.getObject("created_at", OffsetDateTime.class);
        OffsetDateTime resolvedAt = rs.getObject("resolved_at", OffsetDateTime.class);
        String bookingStatus = rs.getString("booking_status");
        String categoryName = rs.getString("category_name");

        String reasonSummary = reason;
        if (reasonSummary != null && reasonSummary.length() > 200) {
            reasonSummary = reasonSummary.substring(0, 200);
        }

        return new AdminDisputeListItemResponse(
                id,
                bookingId,
                status,
                new AdminDisputeListItemResponse.RaisedByInfo(raisedById, raisedByRole, raisedByName),
                reasonSummary,
                createdAt,
                resolvedAt != null ? resolvedAt : createdAt,
                resolvedAt,
                bookingStatus,
                categoryName,
                rs.getString("category"),
                rs.getString("raised_at_booking_status")
        );
    }

    @Transactional(readOnly = true)
    public AdminDisputeDetailResponse getDisputeDetail(Long id) {
        String disputeSql = """
            SELECT d.id, d.booking_id, d.status::text as status, d.raised_by, u.role::text as raised_by_role,
                   COALESCE(cp.full_name, hp.full_name) as raised_by_name,
                   d.reason, d.resolution, d.resolved_by, d.resolved_at, d.created_at,
                   d.category, d.raised_at_booking_status::text as raised_at_booking_status
            FROM disputes d
            JOIN users u ON u.id = d.raised_by
            LEFT JOIN customer_profiles cp ON cp.user_id = d.raised_by
            LEFT JOIN helper_profiles hp ON hp.user_id = d.raised_by
            WHERE d.id = ?
            """;

        List<AdminDisputeDetailResponse.DisputeInfo> disputes = jdbcTemplate.query(disputeSql, (rs, rowNum) -> {
            return new AdminDisputeDetailResponse.DisputeInfo(
                    rs.getLong("id"),
                    rs.getLong("booking_id"),
                    rs.getString("status"),
                    rs.getString("reason"),
                    rs.getString("resolution"),
                    rs.getObject("resolved_by", Long.class),
                    rs.getObject("resolved_at", OffsetDateTime.class),
                    rs.getObject("created_at", OffsetDateTime.class),
                    new AdminDisputeListItemResponse.RaisedByInfo(
                            rs.getLong("raised_by"),
                            rs.getString("raised_by_role"),
                            rs.getString("raised_by_name")
                    ),
                    rs.getString("category"),
                    rs.getString("raised_at_booking_status")
            );
        }, id);

        if (disputes.isEmpty()) {
            throw new ApiException(HttpStatus.NOT_FOUND, "DISPUTE_NOT_FOUND", "Dispute not found with id: " + id);
        }
        AdminDisputeDetailResponse.DisputeInfo disputeInfo = disputes.get(0);

        List<String> allowedNextStatuses;
        switch (disputeInfo.status()) {
            case "OPEN" -> allowedNextStatuses = List.of("IN_REVIEW", "RESOLVED", "REJECTED");
            case "IN_REVIEW" -> allowedNextStatuses = List.of("RESOLVED", "REJECTED");
            default -> allowedNextStatuses = List.of();
        }

        // Fetch full booking detail
        AdminBookingDetailResponse bookingDetail = adminBookingService.getBookingDetail(disputeInfo.bookingId());

        // Other disputes on the same booking
        String otherDisputesSql = """
            SELECT id, status::text as status, raised_by, created_at, reason
            FROM disputes
            WHERE booking_id = ? AND id <> ?
            ORDER BY created_at ASC
            """;
        List<AdminDisputeDetailResponse.OtherDisputeSummary> otherDisputes = jdbcTemplate.query(otherDisputesSql, (rs, rowNum) -> {
            String reason = rs.getString("reason");
            String reasonSummary = reason != null && reason.length() > 200 ? reason.substring(0, 200) : reason;
            return new AdminDisputeDetailResponse.OtherDisputeSummary(
                    rs.getLong("id"),
                    rs.getString("status"),
                    rs.getLong("raised_by"),
                    rs.getObject("created_at", OffsetDateTime.class),
                    reasonSummary
            );
        }, disputeInfo.bookingId(), id);

        // Limit timeline to 50 events in evidence pack
        List<AdminBookingDetailResponse.TimelineEvent> limitedTimeline = bookingDetail.timeline().stream()
                .limit(50)
                .toList();

        AdminDisputeDetailResponse.EvidencePack evidencePack = new AdminDisputeDetailResponse.EvidencePack(
                limitedTimeline,
                bookingDetail.jobSession(),
                bookingDetail.bill(),
                bookingDetail.payments(),
                bookingDetail.ratings(),
                otherDisputes
        );

        return new AdminDisputeDetailResponse(
                disputeInfo,
                allowedNextStatuses,
                bookingDetail.booking(),
                bookingDetail.customer(),
                bookingDetail.helper(),
                evidencePack
        );
    }

    @Transactional
    public AdminUpdateDisputeResponse updateDispute(Long adminId, Long id, AdminUpdateDisputeRequest request) {
        String fetchSql = "SELECT id, booking_id, status::text as status, reason FROM disputes WHERE id = ?";
        List<Map<String, Object>> rows = jdbcTemplate.queryForList(fetchSql, id);
        if (rows.isEmpty()) {
            throw new ApiException(HttpStatus.NOT_FOUND, "DISPUTE_NOT_FOUND", "Dispute not found with id: " + id);
        }

        Map<String, Object> current = rows.get(0);
        String currentStatus = (String) current.get("status");
        Long bookingId = (Long) current.get("booking_id");

        // Terminal check
        if ("RESOLVED".equals(currentStatus) || "REJECTED".equals(currentStatus)) {
            throw new ApiException(HttpStatus.CONFLICT, "DISPUTE_ALREADY_CLOSED", "Dispute is already closed and cannot be modified");
        }

        String targetStatus = request.status() != null ? request.status().trim().toUpperCase(Locale.ROOT) : "";
        if (!ALLOWED_DISPUTE_STATUSES.contains(targetStatus)) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", "Invalid dispute target status: " + request.status());
        }

        // Transition validation
        List<String> allowed;
        if ("OPEN".equals(currentStatus)) {
            allowed = List.of("IN_REVIEW", "RESOLVED", "REJECTED");
        } else if ("IN_REVIEW".equals(currentStatus)) {
            allowed = List.of("RESOLVED", "REJECTED");
        } else {
            allowed = List.of();
        }

        if (!allowed.contains(targetStatus)) {
            throw new ApiException(
                    HttpStatus.CONFLICT,
                    "DISPUTE_TRANSITION_INVALID",
                    "Invalid status transition from " + currentStatus + " to " + targetStatus + ". Allowed: " + allowed
            );
        }

        // Expected status check
        if (request.expectedStatus() != null && !request.expectedStatus().isBlank()) {
            if (!request.expectedStatus().trim().equalsIgnoreCase(currentStatus)) {
                throw new ApiException(
                        HttpStatus.CONFLICT,
                        "DISPUTE_CONFLICT",
                        "Dispute expected status '" + request.expectedStatus() + "' does not match current status '" + currentStatus + "'"
                );
            }
        }

        // Outcome validation for terminal states
        String finalResolution = null;
        if ("RESOLVED".equals(targetStatus) || "REJECTED".equals(targetStatus)) {
            String trimmedOutcome = request.outcome() != null ? request.outcome().trim() : "";
            if (trimmedOutcome.length() < 10 || trimmedOutcome.length() > 2000) {
                throw new ApiException(
                        HttpStatus.BAD_REQUEST,
                        "VALIDATION_ERROR",
                        "Outcome is required and must be between 10 and 2000 characters for closed disputes"
                );
            }
            finalResolution = trimmedOutcome;
        }

        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);
        Long finalResolvedBy = ("RESOLVED".equals(targetStatus) || "REJECTED".equals(targetStatus)) ? adminId : null;
        OffsetDateTime finalResolvedAt = ("RESOLVED".equals(targetStatus) || "REJECTED".equals(targetStatus)) ? now : null;

        String updateSql = """
            UPDATE disputes
            SET status = CAST(? AS dispute_status),
                resolution = COALESCE(?, resolution),
                resolved_by = COALESCE(?, resolved_by),
                resolved_at = COALESCE(?, resolved_at),
                updated_at = ?
            WHERE id = ? AND status = CAST(? AS dispute_status)
            """;

        int updated = jdbcTemplate.update(
                updateSql,
                targetStatus,
                finalResolution,
                finalResolvedBy,
                finalResolvedAt,
                now,
                id,
                currentStatus
        );

        if (updated == 0) {
            // Re-read for specific error
            List<String> recheck = jdbcTemplate.query(
                    "SELECT status::text FROM disputes WHERE id = ?",
                    (rs, rowNum) -> rs.getString("status"),
                    id
            );
            if (recheck.isEmpty()) {
                throw new ApiException(HttpStatus.NOT_FOUND, "DISPUTE_NOT_FOUND", "Dispute not found with id: " + id);
            }
            throw new ApiException(HttpStatus.CONFLICT, "DISPUTE_CONFLICT", "Dispute status was concurrently modified to " + recheck.get(0));
        }

        // Write audit log
        String outcomePreview = finalResolution != null ? (finalResolution.length() > 200 ? finalResolution.substring(0, 200) : finalResolution) : null;
        auditLogService.logAction(
                adminId,
                "DISPUTE_STATUS_CHANGED",
                "disputes",
                id,
                Map.of(
                        "oldStatus", currentStatus,
                        "newStatus", targetStatus,
                        "outcomeLength", finalResolution != null ? finalResolution.length() : 0,
                        "outcomePreview", outcomePreview != null ? outcomePreview : "",
                        "adminId", adminId,
                        "note", request.note() != null ? request.note().trim() : ""
                )
        );

        return new AdminUpdateDisputeResponse(
                id,
                bookingId,
                targetStatus,
                finalResolution,
                finalResolvedBy,
                finalResolvedAt,
                now
        );
    }
}
