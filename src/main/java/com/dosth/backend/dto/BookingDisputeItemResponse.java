package com.dosth.backend.dto;

import java.time.OffsetDateTime;

/**
 * Caller-scoped dispute record returned to the customer or helper who raised it.
 */
public record BookingDisputeItemResponse(
        Long id,
        String status,
        String category,
        String description,
        String resolution,
        OffsetDateTime resolvedAt,
        OffsetDateTime createdAt,
        String raisedAtBookingStatus
) {
}
