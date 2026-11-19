package com.dosth.backend.dto;

import com.fasterxml.jackson.databind.JsonNode;
import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.List;

public record AdminBookingDetailResponse(
        BookingInfo booking,
        CustomerInfo customer,
        HelperInfo helper,
        List<TimelineEvent> timeline,
        JobSessionDetail jobSession,
        BillDetail bill,
        List<PaymentAttempt> payments,
        List<LedgerItem> ledger,
        List<RatingItem> ratings,
        List<DisputeSummary> disputes
) {
    public record BookingInfo(
            Long id,
            String status,
            String bookingType,
            CategorySummary category,
            String addressText,
            OffsetDateTime scheduledAt,
            BigDecimal estimatedHours,
            BigDecimal hourlyRateSnapshot,
            BigDecimal minimumHoursSnapshot,
            BigDecimal commissionPercentSnapshot,
            BigDecimal estimateAmount,
            OffsetDateTime assignedAt,
            OffsetDateTime createdAt,
            OffsetDateTime updatedAt
    ) {}

    public record CategorySummary(
            Long id,
            String name
    ) {}

    public record CustomerInfo(
            Long id,
            String fullName,
            String maskedPhone
    ) {}

    public record HelperInfo(
            Long id,
            String fullName,
            String maskedPhone,
            String approvalStatus
    ) {}

    public record TimelineEvent(
            Long id,
            String eventType,
            ActorSummary actor,
            OffsetDateTime occurredAt,
            JsonNode payload
    ) {}

    public record ActorSummary(
            Long userId,
            String role
    ) {}

    public record JobSessionDetail(
            OffsetDateTime startedAt,
            OffsetDateTime endedAt,
            boolean otpVerified,
            Integer durationMinutes
    ) {}

    public record BillDetail(
            Integer actualMinutes,
            Integer billableMinutes,
            BigDecimal hourlyRateSnapshot,
            BigDecimal minimumHoursSnapshot,
            BigDecimal subtotalAmount,
            BigDecimal commissionPercentSnapshot,
            BigDecimal commissionAmount,
            BigDecimal totalAmount,
            OffsetDateTime calculatedAt
    ) {}

    public record PaymentAttempt(
            Long id,
            String status,
            BigDecimal amount,
            String currency,
            String provider,
            String gatewayOrderId,
            String gatewayPaymentId,
            String method,
            OffsetDateTime paidAt,
            BigDecimal feeAmount,
            BigDecimal feeTaxAmount,
            String failureReason
    ) {}

    public record LedgerItem(
            Long id,
            Long paymentId,
            String entryType,
            String beneficiary,
            BigDecimal amount,
            OffsetDateTime createdAt
    ) {}

    public record RatingItem(
            Long id,
            Long fromUserId,
            Long toUserId,
            Integer score,
            String comment,
            String helperReply,
            OffsetDateTime helperRepliedAt,
            OffsetDateTime createdAt
    ) {}

    public record DisputeSummary(
            Long id,
            String status,
            Long raisedBy,
            String reason,
            String resolution,
            Long resolvedBy,
            OffsetDateTime resolvedAt,
            OffsetDateTime createdAt
    ) {}
}
