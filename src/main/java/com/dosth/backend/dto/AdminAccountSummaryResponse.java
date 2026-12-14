package com.dosth.backend.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import java.time.OffsetDateTime;

public record AdminAccountSummaryResponse(
        Long userId,
        String username,
        String status,
        boolean mustChangePassword,
        boolean totpEnabled,
        OffsetDateTime createdAt,
        AdminActorRef createdBy,
        OffsetDateTime deletedAt,
        @JsonProperty("isCurrent")
        boolean isCurrent
) {
}
