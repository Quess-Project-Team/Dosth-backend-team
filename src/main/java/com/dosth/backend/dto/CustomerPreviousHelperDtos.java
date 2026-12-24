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
            boolean online,
            boolean gpsFresh,
            boolean bookingEligible,
            List<String> eligibilityReasons,
            List<EligibleCategory> eligibleCategories,
            OffsetDateTime lastBookingAt,
            LastCompletedService lastCompletedService,
            long completedBookingCount
    ) {
    }

    public record EligibleCategory(Long categoryId, String categoryName, List<EligibleTask> tasks) {}

    public record EligibleTask(Long taskId, String taskName, Long configurationId, int schemaVersion) {}

    public record RebookEligibilityResponse(
            RebookHelperSummary helper,
            boolean eligible,
            List<String> reasons,
            List<OfferedCategory> offeredCategories,
            LastCompletedService lastCompletedService
    ) {}

    public record RebookHelperSummary(
            Long id,
            String fullName,
            String profilePictureUrl,
            String profilePictureVersion,
            BigDecimal ratingAverage,
            int ratingCount
    ) {}

    public record OfferedCategory(Long categoryId, String categoryName, List<OfferedTask> tasks) {}

    public record OfferedTask(Long taskId, String taskName) {}
}
