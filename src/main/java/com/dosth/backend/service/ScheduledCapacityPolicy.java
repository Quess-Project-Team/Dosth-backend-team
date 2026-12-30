package com.dosth.backend.service;

import java.math.BigDecimal;

/** Discrete capacity math with an explicit exception for one-helper low-supply pools. */
public final class ScheduledCapacityPolicy {
    private ScheduledCapacityPolicy() {}

    public static int reservableHelpers(int eligibleHelpers, BigDecimal safetyBuffer) {
        if (eligibleHelpers < 0 || safetyBuffer == null || safetyBuffer.signum() < 0
                || safetyBuffer.compareTo(BigDecimal.ONE) > 0) {
            throw new IllegalArgumentException("Invalid scheduled capacity inputs");
        }
        // A fractional reserve cannot be represented for a one-helper pool without
        // making that helper unusable. Permit one unit unless policy reserves 100%.
        if (eligibleHelpers == 1 && safetyBuffer.compareTo(BigDecimal.ONE) < 0) return 1;
        return BigDecimal.valueOf(eligibleHelpers)
                .multiply(BigDecimal.ONE.subtract(safetyBuffer))
                .setScale(0, java.math.RoundingMode.FLOOR)
                .intValueExact();
    }

    public static String confidence(int eligibleHelpers) {
        if (eligibleHelpers < 0) throw new IllegalArgumentException("eligibleHelpers must not be negative");
        return eligibleHelpers >= 5 ? "STANDARD" : eligibleHelpers == 0 ? "NONE" : "LOW";
    }
}
