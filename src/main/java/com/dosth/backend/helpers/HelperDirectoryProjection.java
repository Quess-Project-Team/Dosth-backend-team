package com.dosth.backend.helpers;

import java.math.BigDecimal;
import java.time.OffsetDateTime;

public record HelperDirectoryProjection(
        Long userId,
        String fullName,
        String phone,
        String photoObjectKey,
        HelperApprovalStatus approvalStatus,
        BigDecimal ratingAverage,
        Integer ratingCount,
        BigDecimal acceptanceRate,
        OffsetDateTime approvedAt,
        OffsetDateTime createdAt,
        OffsetDateTime updatedAt
) {
}
