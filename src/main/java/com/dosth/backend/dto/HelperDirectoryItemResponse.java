package com.dosth.backend.dto;

import com.dosth.backend.entity.HelperApprovalStatus;
import com.dosth.backend.entity.UserStatus;
import com.fasterxml.jackson.annotation.JsonProperty;
import java.math.BigDecimal;
import java.time.OffsetDateTime;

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
        @JsonProperty("account_status") UserStatus accountStatus
) {
}
