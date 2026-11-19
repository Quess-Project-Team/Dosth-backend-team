package com.dosth.backend.dto;

import com.fasterxml.jackson.databind.JsonNode;
import java.time.OffsetDateTime;

public record AdminAuditLogEntryResponse(
        Long id,
        OffsetDateTime createdAt,
        ActorInfo actor,
        String action,
        String entityType,
        Long entityId,
        JsonNode metadata
) {
    public record ActorInfo(
            Long userId,
            String role,
            String username
    ) {}
}
