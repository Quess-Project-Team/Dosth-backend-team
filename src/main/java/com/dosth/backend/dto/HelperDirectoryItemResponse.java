package com.dosth.backend.dto;

import com.dosth.backend.entity.HelperApprovalStatus;
import com.dosth.backend.entity.UserStatus;
import com.fasterxml.jackson.annotation.JsonProperty;
import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.List;

public record HelperDirectoryItemResponse(
        @JsonProperty("user_id") Long userId,
        @JsonProperty("full_name") String fullName,
        @JsonProperty("phone") String phone,
        @JsonProperty("photo_object_key") String photoObjectKey,
        @JsonProperty("approval_status") HelperApprovalStatus approvalStatus,
        @JsonProperty("rating_average") BigDecimal ratingAverage,
        @JsonProperty("rating_count") Integer ratingCount,
        @JsonProperty("acceptance_rate") BigDecimal acceptanceRate,
        @JsonProperty("approved_at") OffsetDateTime approvedAt,
        @JsonProperty("created_at") OffsetDateTime createdAt,
        @JsonProperty("updated_at") OffsetDateTime updatedAt,
        @JsonProperty("account_status") UserStatus accountStatus,
        @JsonProperty("total_bookings") long totalBookings,
        @JsonProperty("categories") List<String> categories,
        @JsonProperty("last_active") OffsetDateTime lastActive
) {
    public HelperDirectoryItemResponse {
        categories = categories == null ? List.of() : List.copyOf(categories);
    }

    public HelperDirectoryItemResponse(
            Long userId,
            String fullName,
            String phone,
            String photoObjectKey,
            HelperApprovalStatus approvalStatus,
            BigDecimal ratingAverage,
            Integer ratingCount,
            BigDecimal acceptanceRate,
            OffsetDateTime approvedAt,
            OffsetDateTime createdAt,
            OffsetDateTime updatedAt,
            UserStatus accountStatus
    ) {
        this(userId, fullName, phone, photoObjectKey, approvalStatus, ratingAverage, ratingCount,
                acceptanceRate, approvedAt, createdAt, updatedAt, accountStatus, 0L, List.of(), null);
    }
}
