package com.dosth.backend.dto;

import java.time.OffsetDateTime;

public record AdminUpdateDisputeResponse(
        Long id,
        Long bookingId,
        String status,
        String resolution,
        Long resolvedBy,
        OffsetDateTime resolvedAt,
        OffsetDateTime updatedAt
) {}
