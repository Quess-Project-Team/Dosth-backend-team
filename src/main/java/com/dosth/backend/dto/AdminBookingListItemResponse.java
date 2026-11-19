package com.dosth.backend.dto;

import java.math.BigDecimal;
import java.time.OffsetDateTime;

public record AdminBookingListItemResponse(
        Long id,
        String status,
        String bookingType,
        CategorySummary category,
        UserSummary customer,
        UserSummary helper,
        OffsetDateTime scheduledAt,
        OffsetDateTime createdAt,
        BigDecimal estimateAmount,
        BigDecimal finalAmount,
        String paymentStatus,
        boolean hasOpenDispute
) {
    public record CategorySummary(
            Long id,
            String name
    ) {}

    public record UserSummary(
            Long id,
            String fullName
    ) {}
}
