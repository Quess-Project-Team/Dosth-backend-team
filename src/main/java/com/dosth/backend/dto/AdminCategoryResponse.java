package com.dosth.backend.dto;

import java.time.OffsetDateTime;

public record AdminCategoryResponse(
        Long id,
        String name,
        String description,
        boolean active,
        boolean hasRate,
        OffsetDateTime createdAt,
        OffsetDateTime updatedAt,
        CategoryRateSummaryDto currentRate,
        long helperCount,
        long bookingCount,
        CategoryImpactDto impact
) {
}
