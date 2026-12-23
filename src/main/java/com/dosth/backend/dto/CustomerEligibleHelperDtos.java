package com.dosth.backend.dto;

import java.math.BigDecimal;

public final class CustomerEligibleHelperDtos {
    private CustomerEligibleHelperDtos() {}

    public record EligibleHelper(long helperId, String displayName, String profilePictureUrl,
            String profilePictureVersion, BigDecimal rating, int reviewCount,
            long approximateDistanceMeters, boolean availableNow, boolean directBookingEligible) {}
}
