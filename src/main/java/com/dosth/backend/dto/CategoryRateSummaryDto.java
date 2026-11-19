package com.dosth.backend.dto;

import java.math.BigDecimal;
import java.time.OffsetDateTime;

public record CategoryRateSummaryDto(
        Long rateId,
        BigDecimal hourlyRate,
        BigDecimal minimumHours,
        BigDecimal commissionPercent,
        OffsetDateTime effectiveFrom
) {
}
