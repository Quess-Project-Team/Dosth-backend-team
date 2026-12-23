package com.dosth.backend.dto;

import java.time.OffsetDateTime;

public record AdminDisputeListItemResponse(
        Long id,
        Long bookingId,
        String status,
        RaisedByInfo raisedBy,
        String reasonSummary,
        OffsetDateTime createdAt,
        OffsetDateTime updatedAt,
        OffsetDateTime resolvedAt,
        String bookingStatus,
        String categoryName,
        String category,
        String raisedAtBookingStatus
) {
    public record RaisedByInfo(
            Long userId,
            String role,
            String fullName
    ) {}
}
