package com.dosth.backend.dto;

import java.time.OffsetDateTime;
import java.util.List;

public record AdminDisputeDetailResponse(
        DisputeInfo dispute,
        List<String> allowedNextStatuses,
        AdminBookingDetailResponse.BookingInfo booking,
        AdminBookingDetailResponse.CustomerInfo customer,
        AdminBookingDetailResponse.HelperInfo helper,
        EvidencePack evidence
) {
    public record DisputeInfo(
            Long id,
            Long bookingId,
            String status,
            String reason,
            String resolution,
            Long resolvedBy,
            OffsetDateTime resolvedAt,
            OffsetDateTime createdAt,
            AdminDisputeListItemResponse.RaisedByInfo raisedBy,
            String category,
            String raisedAtBookingStatus
    ) {}

    public record EvidencePack(
            List<AdminBookingDetailResponse.TimelineEvent> timeline,
            AdminBookingDetailResponse.JobSessionDetail jobSession,
            AdminBookingDetailResponse.BillDetail bill,
            List<AdminBookingDetailResponse.PaymentAttempt> payments,
            List<AdminBookingDetailResponse.RatingItem> ratings,
            List<OtherDisputeSummary> otherDisputes
    ) {}

    public record OtherDisputeSummary(
            Long id,
            String status,
            Long raisedBy,
            OffsetDateTime createdAt,
            String reasonSummary
    ) {}
}
