package com.dosth.backend.dto;

import com.dosth.backend.service.DisputeRules;
import com.fasterxml.jackson.annotation.JsonInclude;
import jakarta.validation.constraints.*;
import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.List;

public final class CustomerMobileDtos {

    private CustomerMobileDtos() {
    }

    // Profile DTOs
    public record CustomerProfileUpdateRequest(
            @NotBlank @Size(max = 150) String fullName
    ) {}

    public record CustomerProfileResponse(
            Long id,
            String fullName,
            String phone,
            String email,
            OffsetDateTime createdAt,
            boolean hasProfilePicture,
            String profilePictureVersion
    ) {
        public CustomerProfileResponse(
                Long id,
                String fullName,
                String phone,
                String email,
                OffsetDateTime createdAt
        ) {
            this(id, fullName, phone, email, createdAt, false, null);
        }
    }

    // Address DTOs
    public record AddressRequest(
            @NotBlank @Size(max = 50) String label,
            @NotBlank @Size(max = 250) String addressLine1,
            @Size(max = 250) String addressLine2,
            @Size(max = 250) String landmark,
            @NotBlank @Size(max = 100) String city,
            @NotBlank @Size(max = 20) String postalCode,
            @NotNull @DecimalMin("-90.0") @DecimalMax("90.0") BigDecimal latitude,
            @NotNull @DecimalMin("-180.0") @DecimalMax("180.0") BigDecimal longitude,
            Boolean isDefault,
            @Size(max = 1000) String bookingInstructions
    ) {}

    public record AddressResponse(
            Long id,
            Long customerId,
            String label,
            String addressLine1,
            String addressLine2,
            String landmark,
            String city,
            String postalCode,
            BigDecimal latitude,
            BigDecimal longitude,
            boolean isDefault,
            String bookingInstructions,
            OffsetDateTime createdAt,
            OffsetDateTime updatedAt
    ) {}

    // Catalog DTOs
    public record CategoryItemResponse(
            Long id,
            String name,
            String description,
            boolean active,
            BigDecimal startingHourlyRate,
            BigDecimal minimumHours,
            String imageUrl,
            int displayOrder
    ) {
        public CategoryItemResponse(
                Long id,
                String name,
                String description,
                boolean active,
                BigDecimal startingHourlyRate,
                BigDecimal minimumHours
        ) {
            this(id, name, description, active, startingHourlyRate, minimumHours, null, 0);
        }
    }

    public record TaskItemResponse(
            Long id,
            Long categoryId,
            String name,
            String description,
            boolean active,
            String imageUrl,
            int displayOrder
    ) {
        public TaskItemResponse(
                Long id,
                Long categoryId,
                String name,
                String description,
                boolean active
        ) {
            this(id, categoryId, name, description, active, null, 0);
        }
    }

    public record CategoryFormConfigResponse(
            Long categoryId,
            String categoryName,
            BigDecimal hourlyRate,
            BigDecimal minimumHours,
            BigDecimal commissionPercent,
            boolean supportsInstant,
            boolean supportsScheduled
    ) {}

    // Location DTOs
    public record LocationValidationRequest(
            @NotNull @DecimalMin("-90.0") @DecimalMax("90.0") BigDecimal latitude,
            @NotNull @DecimalMin("-180.0") @DecimalMax("180.0") BigDecimal longitude,
            String addressText,
            String postalCode
    ) {}

    public record LocationValidationResponse(
            boolean serviceable,
            String zone,
            String message,
            BigDecimal latitude,
            BigDecimal longitude
    ) {}

    // Notification DTOs
    public record CustomerNotificationResponse(
            Long id,
            Long bookingId,
            String eventType,
            String channel,
            String status,
            OffsetDateTime createdAt
    ) {}

    // Booking Estimate DTOs
    public record BookingEstimateRequest(
            @NotNull Long categoryId,
            List<Long> taskIds,
            @NotNull @DecimalMin("-90.0") @DecimalMax("90.0") BigDecimal latitude,
            @NotNull @DecimalMin("-180.0") @DecimalMax("180.0") BigDecimal longitude,
            String addressText,
            OffsetDateTime scheduledAt,
            @DecimalMin("0.5") @DecimalMax("24.0") BigDecimal estimatedHours
    ) {}

    public record BookingEstimateResponse(
            Long categoryId,
            String categoryName,
            List<Long> taskIds,
            BigDecimal estimatedHours,
            BigDecimal hourlyRate,
            BigDecimal basePrice,
            BigDecimal feeAmount,
            BigDecimal taxAmount,
            BigDecimal totalEstimate
    ) {}

    // Booking Creation & Detail DTOs
    public record CustomerBookingCreateRequest(
            @NotNull Long categoryId,
            List<Long> taskIds,
            @NotBlank @Size(max = 500) String addressText,
            @NotNull @DecimalMin("-90.0") @DecimalMax("90.0") BigDecimal latitude,
            @NotNull @DecimalMin("-180.0") @DecimalMax("180.0") BigDecimal longitude,
            OffsetDateTime scheduledAt,
            @DecimalMin("0.5") @DecimalMax("24.0") BigDecimal estimatedHours,
            @Size(max = 1000) String bookingInstructions
    ) {}

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record CustomerBookingDetailResponse(
            Long id,
            Long customerId,
            Long helperId,
            String helperName,
            String helperPhone,
            Long categoryId,
            String categoryName,
            String bookingType,
            String status,
            String addressText,
            Double latitude,
            Double longitude,
            OffsetDateTime scheduledAt,
            BigDecimal estimatedHours,
            BigDecimal hourlyRate,
            BigDecimal estimateAmount,
            OffsetDateTime startedAt,
            OffsetDateTime endedAt,
            OffsetDateTime createdAt,
            com.fasterxml.jackson.databind.JsonNode dynamicPricing
    ) {
        public CustomerBookingDetailResponse(Long id,
            Long customerId,
            Long helperId,
            String helperName,
            String helperPhone,
            Long categoryId,
            String categoryName,
            String bookingType,
            String status,
            String addressText,
            Double latitude,
            Double longitude,
            OffsetDateTime scheduledAt,
            BigDecimal estimatedHours,
            BigDecimal hourlyRate,
            BigDecimal estimateAmount,
            OffsetDateTime startedAt,
            OffsetDateTime endedAt,
            OffsetDateTime createdAt){
            this(id,customerId,helperId,helperName,helperPhone,categoryId,categoryName,bookingType,status,addressText,latitude,longitude,scheduledAt,estimatedHours,hourlyRate,estimateAmount,startedAt,endedAt,createdAt,null);
        }
    }

    public record BookingCancellationRequest(
            @NotBlank @Size(max = 500) String reason
    ) {}

    // Discovery & Helper DTOs
    public record PublicHelperResponse(
            Long id,
            String fullName,
            String profilePictureUrl,
            String profilePictureVersion,
            BigDecimal ratingAverage,
            Integer ratingCount,
            BigDecimal acceptanceRate,
            List<String> categories
    ) {}

    public record HelperReviewResponse(
            Long id,
            Long bookingId,
            int score,
            String comment,
            OffsetDateTime createdAt,
            String helperReply
    ) {}

    // Tracking & Session DTOs
    public record BookingTrackingResponse(
            Long bookingId,
            String status,
            Long helperId,
            String helperName,
            Double helperLatitude,
            Double helperLongitude,
            OffsetDateTime lastLocationAt
    ) {}

    public record CustomerJobSessionResponse(
            Long bookingId,
            String status,
            OffsetDateTime startedAt,
            OffsetDateTime endedAt,
            Long elapsedMinutes
    ) {}

    public record CustomerJobStartOtpResponse(
            Long bookingId,
            String code,
            OffsetDateTime expiresAt,
            String message
    ) {}

    public record CustomerOvertimeResponse(
            Long id,
            Long bookingId,
            int additionalMinutes,
            String status,
            OffsetDateTime expiresAt
    ) {}

    public record CustomerOvertimeDecisionRequest(
            @NotNull Boolean approve
    ) {}

    // Feedback DTOs
    public record CustomerDisputeRequest(
            @NotBlank @Size(max = 2000) String description,
            @Pattern(regexp = DisputeRules.CATEGORY_REGEX, message = DisputeRules.INVALID_CATEGORY_MESSAGE) String category
    ) {
        public CustomerDisputeRequest(String description) {
            this(description, null);
        }
    }

    public record CustomerRatingRequest(
            @NotNull @Min(1) @Max(5) Integer score,
            @Size(max = 2000) String comment
    ) {}

    public record CustomerPageResponse<T>(
            List<T> content,
            int page,
            int size,
            long totalElements,
            int totalPages,
            boolean first,
            boolean last
    ) {}

    public record DeviceRegistrationRequest(
            @NotBlank @Pattern(regexp = "ANDROID|IOS") String platform,
            @NotBlank @Size(max = 2048) String token,
            @NotNull Boolean active
    ) {}
}
