package com.dosth.backend.service;

import java.math.BigDecimal;
import java.math.RoundingMode;

public final class BillCalculator {

    private static final BigDecimal HUNDRED = new BigDecimal("100");
    private static final BigDecimal SIXTY = new BigDecimal("60");

    private BillCalculator() {
    }

    public record CalculatedBill(
            int actualMinutes,
            int billableMinutes,
            BigDecimal hourlyRate,
            BigDecimal minimumHours,
            BigDecimal subtotal,
            BigDecimal commissionPercent,
            BigDecimal commissionAmount,
            BigDecimal totalAmount
    ) {
    }

    public static CalculatedBill calculate(
            int actualMinutes,
            BigDecimal hourlyRate,
            BigDecimal minimumHours,
            BigDecimal commissionPercent
    ) {
        if (actualMinutes < 0) {
            throw new IllegalArgumentException("Actual minutes must be non-negative");
        }
        if (hourlyRate == null || hourlyRate.compareTo(BigDecimal.ZERO) < 0) {
            throw new IllegalArgumentException("Hourly rate must be non-negative");
        }
        BigDecimal safeMinimumHours = minimumHours != null ? minimumHours : BigDecimal.ZERO;
        BigDecimal safeCommissionPercent = commissionPercent != null ? commissionPercent : BigDecimal.ZERO;

        int minMinutes = safeMinimumHours.multiply(SIXTY).setScale(0, RoundingMode.HALF_UP).intValue();
        int roundedMinutes = (int) (Math.ceil(actualMinutes / 30.0) * 30);
        int billableMinutes = Math.max(roundedMinutes, minMinutes);

        BigDecimal subtotal = hourlyRate
                .multiply(BigDecimal.valueOf(billableMinutes))
                .divide(SIXTY, 2, RoundingMode.HALF_UP);

        BigDecimal commissionAmount = subtotal
                .multiply(safeCommissionPercent)
                .divide(HUNDRED, 2, RoundingMode.HALF_UP);

        BigDecimal totalAmount = subtotal;

        return new CalculatedBill(
                actualMinutes,
                billableMinutes,
                hourlyRate.setScale(2, RoundingMode.HALF_UP),
                safeMinimumHours.setScale(2, RoundingMode.HALF_UP),
                subtotal,
                safeCommissionPercent.setScale(2, RoundingMode.HALF_UP),
                commissionAmount,
                totalAmount
        );
    }
}
