package com.dosth.backend.dto;

import java.math.BigDecimal;
import java.time.Instant;

public record BillingRecordDto(
        Long id,
        Long bookingId,
        int actualMinutes,
        int billableMinutes,
        BigDecimal hourlyRateSnapshot,
        BigDecimal minimumHoursSnapshot,
        BigDecimal subtotalAmount,
        BigDecimal commissionPercentSnapshot,
        BigDecimal commissionAmount,
        BigDecimal totalAmount,
        Instant calculatedAt
) {
}
