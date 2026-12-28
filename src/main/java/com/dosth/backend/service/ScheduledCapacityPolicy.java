package com.dosth.backend.service;

import java.math.BigDecimal;

/** Discrete capacity math that preserves the configured reserve in whole-helper units. */
public final class ScheduledCapacityPolicy {
    private ScheduledCapacityPolicy() {}

    public static int reservableHelpers(int eligibleHelpers, BigDecimal safetyBuffer) {
        if (eligibleHelpers < 0 || safetyBuffer == null || safetyBuffer.signum() < 0
                || safetyBuffer.compareTo(BigDecimal.ONE) > 0) {
            throw new IllegalArgumentException("Invalid scheduled capacity inputs");
        }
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
