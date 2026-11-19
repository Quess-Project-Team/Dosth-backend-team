package com.dosth.backend.service;

import com.dosth.backend.common.exception.ApiException;
import com.dosth.backend.dto.AdminAuditLogEntryResponse;
import com.dosth.backend.dto.AdminAuditLogPageResponse;
import com.fasterxml.jackson.databind.JsonNode;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class AdminAuditLogQueryService {

    private static final ZoneId KOLKATA_ZONE = ZoneId.of("Asia/Kolkata");

    private final JdbcTemplate jdbcTemplate;
    private final AuditMetadataRedactor redactor;

    public AdminAuditLogQueryService(JdbcTemplate jdbcTemplate, AuditMetadataRedactor redactor) {
        this.jdbcTemplate = jdbcTemplate;
        this.redactor = redactor;
    }

    @Transactional(readOnly = true)
    public AdminAuditLogPageResponse queryAuditLogs(
            int page,
            int size,
            Long actorUserId,
            List<String> actions,
            String entityType,
            Long entityId,
            LocalDate from,
            LocalDate to
    ) {
        if (page < 0) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_PARAMETER", "Page must be greater than or equal to 0");
        }
        if (size < 1 || size > 100) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_PARAMETER", "Size must be between 1 and 100");
        }

        LocalDate toDate = to != null ? to : LocalDate.now(KOLKATA_ZONE);
        LocalDate fromDate = from != null ? from : toDate.minusDays(30);

        if (fromDate.isAfter(toDate)) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_PARAMETER", "'from' date must be on or before 'to' date");
        }
        if (ChronoUnit.DAYS.between(fromDate, toDate) > 366) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_PARAMETER", "Date range must not exceed 366 days");
        }

        OffsetDateTime fromStart = fromDate.atStartOfDay(KOLKATA_ZONE).toOffsetDateTime();
        OffsetDateTime toEndExclusive = toDate.plusDays(1).atStartOfDay(KOLKATA_ZONE).toOffsetDateTime();

        StringBuilder whereClause = new StringBuilder(" WHERE a.created_at >= ? AND a.created_at < ? ");
        List<Object> params = new ArrayList<>();
        params.add(fromStart);
        params.add(toEndExclusive);

        if (actorUserId != null) {
            whereClause.append(" AND a.actor_user_id = ?");
            params.add(actorUserId);
        }

        if (actions != null && !actions.isEmpty()) {
            List<String> validActions = actions.stream()
                    .filter(a -> a != null && !a.isBlank())
                    .map(String::trim)
                    .toList();
            if (!validActions.isEmpty()) {
                whereClause.append(" AND a.action IN (");
                for (int i = 0; i < validActions.size(); i++) {
                    if (i > 0) whereClause.append(", ");
                    whereClause.append("?");
                    params.add(validActions.get(i));
                }
                whereClause.append(")");
            }
        }

        if (entityType != null && !entityType.isBlank()) {
            whereClause.append(" AND a.entity_type = ?");
            params.add(entityType.trim());
        }

        if (entityId != null) {
            whereClause.append(" AND a.entity_id = ?");
            params.add(entityId);
        }

        String countSql = "SELECT count(*) FROM audit_logs a " + whereClause;
        Long totalLong = jdbcTemplate.queryForObject(countSql, Long.class, params.toArray());
        long totalElements = totalLong != null ? totalLong : 0L;
        int totalPages = size > 0 ? (int) Math.ceil((double) totalElements / size) : 0;

        String dataSql = """
            SELECT a.id, a.actor_user_id, u.role::text as actor_role,
                   COALESCE(ac.username, uc.username) as actor_username,
                   a.action, a.entity_type, a.entity_id, a.metadata::text as metadata_raw, a.created_at
            FROM audit_logs a
            LEFT JOIN users u ON u.id = a.actor_user_id
            LEFT JOIN admin_credentials ac ON ac.user_id = a.actor_user_id
            LEFT JOIN user_credentials uc ON uc.user_id = a.actor_user_id
            """ + whereClause + " ORDER BY a.created_at DESC, a.id DESC LIMIT ? OFFSET ?";

        List<Object> queryParams = new ArrayList<>(params);
        queryParams.add(size);
        queryParams.add((long) page * size);

        List<AdminAuditLogEntryResponse> content = jdbcTemplate.query(dataSql, this::mapAuditLogEntry, queryParams.toArray());

        boolean first = page == 0;
        boolean last = page >= totalPages - 1 || totalPages == 0;

        return new AdminAuditLogPageResponse(content, page, size, totalElements, totalPages, first, last);
    }

    private AdminAuditLogEntryResponse mapAuditLogEntry(ResultSet rs, int rowNum) throws SQLException {
        Long id = rs.getLong("id");
        Long actorUserId = rs.getObject("actor_user_id", Long.class);
        String actorRole = rs.getString("actor_role");
        String actorUsername = rs.getString("actor_username");
        String action = rs.getString("action");
        String entityType = rs.getString("entity_type");
        Long entityId = rs.getObject("entity_id", Long.class);
        String metadataRaw = rs.getString("metadata_raw");
        OffsetDateTime createdAt = rs.getObject("created_at", OffsetDateTime.class);

        JsonNode redactedMetadata = redactor.redactJsonString(metadataRaw);

        AdminAuditLogEntryResponse.ActorInfo actor = null;
        if (actorUserId != null) {
            actor = new AdminAuditLogEntryResponse.ActorInfo(actorUserId, actorRole, actorUsername);
        }

        return new AdminAuditLogEntryResponse(
                id,
                createdAt,
                actor,
                action,
                entityType,
                entityId,
                redactedMetadata
        );
    }
}
