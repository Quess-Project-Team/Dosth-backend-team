package com.dosth.backend.dto;

import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotNull;
import java.math.BigDecimal;
import java.time.OffsetDateTime;

public record AdminPublishRateRequest(
        @NotNull(message = "Hourly rate is required")
        @DecimalMin(value = "0.01", message = "Hourly rate must be greater than zero")
        @DecimalMax(value = "100000.00", message = "Hourly rate must not exceed 100000.00")
        @Digits(integer = 6, fraction = 2, message = "Hourly rate scale must be at most 2")
        BigDecimal hourlyRate,

        @NotNull(message = "Minimum hours is required")
        @DecimalMin(value = "0.5", message = "Minimum hours must be at least 0.5")
        @DecimalMax(value = "24.0", message = "Minimum hours must not exceed 24.0")
        BigDecimal minimumHours,

        @NotNull(message = "Commission percent is required")
        @DecimalMin(value = "0.00", message = "Commission percent must be at least 0")
        @DecimalMax(value = "100.00", message = "Commission percent must not exceed 100")
        @Digits(integer = 3, fraction = 2, message = "Commission percent scale must be at most 2")
        BigDecimal commissionPercent,

        OffsetDateTime effectiveFrom
) {
}
