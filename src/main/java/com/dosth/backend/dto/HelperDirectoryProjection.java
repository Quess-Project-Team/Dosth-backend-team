package com.dosth.backend.dto;

import com.dosth.backend.entity.HelperApprovalStatus;
import com.dosth.backend.entity.UserStatus;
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
        OffsetDateTime updatedAt,
        UserStatus accountStatus
) {
}
