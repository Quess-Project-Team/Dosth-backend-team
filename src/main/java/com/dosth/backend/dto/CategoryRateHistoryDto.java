package com.dosth.backend.dto;

import java.math.BigDecimal;
import java.time.OffsetDateTime;

public record CategoryRateHistoryDto(
        Long id,
        Long categoryId,
        BigDecimal hourlyRate,
        BigDecimal minimumHours,
        BigDecimal commissionPercent,
        OffsetDateTime effectiveFrom,
        OffsetDateTime effectiveTo,
        String status,
        OffsetDateTime createdAt
) {
}
