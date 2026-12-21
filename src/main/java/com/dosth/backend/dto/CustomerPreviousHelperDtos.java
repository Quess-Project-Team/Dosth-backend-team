package com.dosth.backend.dto;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.List;

public final class CustomerPreviousHelperDtos {
    private CustomerPreviousHelperDtos() {
    }

    public record LastCompletedService(
            Long categoryId,
            String categoryName,
            List<Long> taskIds,
            List<String> taskNames
    ) {
    }

    public record PreviousHelperResponse(
            Long id,
            String fullName,
            String profilePictureUrl,
            String profilePictureVersion,
            BigDecimal ratingAverage,
            int ratingCount,
            OffsetDateTime lastBookingAt,
            LastCompletedService lastCompletedService,
            long completedBookingCount
    ) {
    }
}
