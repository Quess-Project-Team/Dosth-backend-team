package com.dosth.backend.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

@Service
public class AdminAuditLogService {

    private static final Logger log = LoggerFactory.getLogger(AdminAuditLogService.class);

    private final JdbcTemplate jdbcTemplate;
    private final ObjectMapper objectMapper;

    public AdminAuditLogService(JdbcTemplate jdbcTemplate, ObjectMapper objectMapper) {
        this.jdbcTemplate = jdbcTemplate;
        this.objectMapper = objectMapper;
    }

    public void logAction(Long actorUserId, String action, String entityType, Long entityId, Map<String, Object> metadata) {
        String metadataJson = null;
        if (metadata != null && !metadata.isEmpty()) {
            try {
                metadataJson = objectMapper.writeValueAsString(metadata);
            } catch (Exception e) {
                log.warn("Failed to serialize audit log metadata for action {}: {}", action, e.getMessage());
            }
        }

        jdbcTemplate.update("""
            INSERT INTO audit_logs (actor_user_id, action, entity_type, entity_id, metadata, created_at)
            VALUES (?, ?, ?, ?, CAST(? AS jsonb), NOW())
            """,
            actorUserId,
            action,
            entityType,
            entityId,
            metadataJson
        );
    }
}
