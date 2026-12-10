package com.dosth.backend.dto;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.Map;

public record AdminDashboardResponse(
        CustomerMetrics customers,
        HelperMetrics helpers,
        KycMetrics kyc,
        BookingMetrics bookings,
        PaymentMetrics payments,
        EarningMetrics earnings,
        CatalogMetrics catalog,
        OffsetDateTime generatedAt,
        DateRange range
) {
    public record CustomerMetrics(
            long total,
            long active,
            long blocked,
            long newInRange
    ) {}

    public record HelperMetrics(
            long total,
            Map<String, Long> byApprovalStatus,
            long activeAccounts,
            long newInRange,
            long activeApprovedHelpers,
            long activePendingHelpers,
            long suspendedHelpers,
            long deactivatedHelpers
    ) {}

    public record KycMetrics(
            long pendingReview,
            long inReview,
            long approved,
            long rejected,
            long draft,
            Long newestPendingAgeHours
    ) {}

    public record BookingMetrics(
            long total,
            Map<String, Long> byStatus,
            long createdInRange,
            long completedInRange
    ) {}

    public record PaymentMetrics(
            Map<String, Long> countByStatus,
            long paidInRangeCount,
            BigDecimal grossCollectedInRange,
            long failedInRange
    ) {}

    public record EarningMetrics(
            BigDecimal platformCommissionInRange,
            BigDecimal gatewayFeesInRange,
            BigDecimal helperEarningsInRange
    ) {}

    public record CatalogMetrics(
            long activeCategories,
            long inactiveCategories,
            long categoriesWithoutCurrentRate
    ) {}

    public record DateRange(
            LocalDate from,
            LocalDate to
    ) {}
}
