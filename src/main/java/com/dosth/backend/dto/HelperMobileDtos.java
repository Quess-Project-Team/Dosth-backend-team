package com.dosth.backend.dto;

import com.dosth.backend.common.exception.ApiException;
import com.dosth.backend.repository.HelperCategoryRepository.Category;
import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;
import jakarta.validation.constraints.*;
import jakarta.validation.constraints.Pattern;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.springframework.http.HttpStatus;

public final class HelperMobileDtos {
    private HelperMobileDtos() {}

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record Profile(long helperId, String fullName, String nickname, String phone, String photoObjectKey,
            String approvalStatus, String kycStatus, BigDecimal ratingAverage, int ratingCount,
            BigDecimal acceptanceRate, List<Category> categories, OffsetDateTime createdAt,
            OffsetDateTime updatedAt, String accountStatus,
            boolean hasProfilePicture, String profilePictureVersion) {
        public Profile(long helperId, String fullName, String phone, String photoObjectKey,
                String approvalStatus, String kycStatus, BigDecimal ratingAverage, int ratingCount,
                BigDecimal acceptanceRate, List<Category> categories, OffsetDateTime createdAt,
                OffsetDateTime updatedAt, String accountStatus,
                boolean hasProfilePicture, String profilePictureVersion) {
            this(helperId, fullName, null, phone, photoObjectKey, approvalStatus, kycStatus, ratingAverage,
                    ratingCount, acceptanceRate, categories, createdAt, updatedAt, accountStatus,
                    hasProfilePicture, profilePictureVersion);
        }
        public Profile(long helperId, String fullName, String phone, String photoObjectKey,
                String approvalStatus, String kycStatus, BigDecimal ratingAverage, int ratingCount,
                BigDecimal acceptanceRate, List<Category> categories, OffsetDateTime createdAt,
                OffsetDateTime updatedAt, String accountStatus) {
            this(helperId, fullName, null, phone, photoObjectKey, approvalStatus, kycStatus, ratingAverage,
                    ratingCount, acceptanceRate, categories, createdAt, updatedAt, accountStatus, false, null);
        }
    }

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record Categories(List<Category> available, List<Category> selected) {}

    public record CategoriesUpdate(List<Long> categoryIds) {
        @JsonCreator(mode = JsonCreator.Mode.DELEGATING)
        public static CategoriesUpdate parse(JsonNode body) {
            fields(body, Set.of("category_ids"));
            JsonNode array = body.get("category_ids");
            if (array == null || array.isNull() || !array.isArray()) {
                throw invalid("category_ids", "A list of category IDs is required");
            }
            if (array.isEmpty()) {
                throw invalid("category_ids", "At least one active category is required");
            }
            if (array.size() > 100) {
                throw invalid("category_ids", "Select up to 100 categories");
            }
            List<Long> ids = new ArrayList<>();
            Set<Long> seen = new HashSet<>();
            for (JsonNode element : array) {
                if (element == null || !element.isIntegralNumber() || !element.canConvertToLong() || element.longValue() <= 0) {
                    throw invalid("category_ids", "Positive category IDs are required");
                }
                long value = element.longValue();
                if (!seen.add(value)) {
                    throw invalid("category_ids", "Duplicate categories are not allowed");
                }
                ids.add(value);
            }
            return new CategoriesUpdate(List.copyOf(ids));
        }
    }

    public record ProfileUpdate(
            @NotBlank(message = "Nickname is required")
            @Size(max = 50, message = "Nickname must not exceed 50 characters")
            @Pattern(regexp = "^[A-Za-z]+( [A-Za-z]+)*$", message = "Nickname must contain only English alphabetic words separated by single spaces")
            String nickname) {
        @JsonCreator(mode = JsonCreator.Mode.DELEGATING)
        public static ProfileUpdate parse(JsonNode body) {
            fields(body, Set.of("nickname"));
            JsonNode nick = body.get("nickname");
            if (nick == null || !nick.isTextual()) throw invalid("nickname", "Nickname is required");
            String raw = nick.textValue();
            if (raw.chars().anyMatch(Character::isISOControl)) throw invalid("nickname", "Control characters are not allowed");
            String value = raw.trim();
            if (value.isBlank()) throw invalid("nickname", "Nickname is required");
            if (!value.matches("^[A-Za-z]+( [A-Za-z]+)*$")) {
                throw invalid("nickname", "Nickname must contain only English alphabetic words separated by single spaces");
            }
            if (value.length() > 50) {
                throw invalid("nickname", "Nickname must not exceed 50 characters");
            }
            return new ProfileUpdate(value);
        }
    }

    public record AvailabilityRequest(@NotNull Boolean online) {
        @JsonCreator(mode = JsonCreator.Mode.DELEGATING)
        public static AvailabilityRequest parse(JsonNode body) {
            fields(body, Set.of("online"));
            JsonNode online = body.get("online");
            if (online == null || !online.isBoolean()) throw invalid("online", "A boolean is required");
            return new AvailabilityRequest(online.booleanValue());
        }
    }

    public record LocationRequest(
            @NotNull @DecimalMin("-90") @DecimalMax("90") Double latitude,
            @NotNull @DecimalMin("-180") @DecimalMax("180") Double longitude,
            @NotNull @DecimalMin("0") @DecimalMax("10000") Double accuracyMeters,
            @NotNull Instant capturedAt) {
        @JsonCreator(mode = JsonCreator.Mode.DELEGATING)
        public static LocationRequest parse(JsonNode body) {
            fields(body, Set.of("latitude", "longitude", "accuracy_meters", "captured_at"));
            Instant captured;
            try {
                JsonNode value = body.get("captured_at");
                if (value == null || !value.isTextual()) throw new IllegalArgumentException();
                captured = Instant.parse(value.textValue());
            } catch (RuntimeException e) {
                throw invalid("captured_at", "An ISO-8601 timestamp with an offset is required");
            }
            return new LocationRequest(number(body, "latitude"), number(body, "longitude"),
                    number(body, "accuracy_meters"), captured);
        }
    }

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record Location(double latitude, double longitude, double accuracyMeters,
            Instant capturedAt, Instant receivedAt, Instant freshUntil) {}

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record Availability(String status, boolean eligible, List<String> reasons,
            Instant expiresAt, boolean locationFresh, Location location, Instant serverTime,
            long presenceLeaseSeconds, long locationMaxAgeSeconds) {
        @com.fasterxml.jackson.annotation.JsonProperty("dispatch_ready")
        public boolean dispatchReady(){return eligible&&"ONLINE".equals(status)&&locationFresh;}
        @com.fasterxml.jackson.annotation.JsonProperty("dispatch_readiness_reasons")
        public List<String> dispatchReadinessReasons(){
            var result=new java.util.ArrayList<>(reasons);
            if(!"ONLINE".equals(status))result.add("PRESENCE_NOT_ONLINE");
            if(!locationFresh)result.add(location==null?"LOCATION_MISSING_OR_STALE":"LOCATION_STALE");
            return List.copyOf(result);
        }
    }

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record ActiveBooking(long bookingId, String status, String bookingType, String category,
            OffsetDateTime scheduledAt, OffsetDateTime startedAt) {}

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record Dashboard(Profile profile, Availability availability, long completedJobs,
            long activeBookingCount, List<ActiveBooking> activeBookings, EarningsTotals earnings,
            HelperEarningsResponse todayEarnings, Instant serverTime) {}

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record EarningsTotals(long billedJobs, long unbilledCompletedJobsAllTime,
            BigDecimal subtotal, BigDecimal commission, BigDecimal calculatedNet,
            BigDecimal verifiedPaidNet, BigDecimal pendingNet, boolean settlementVerificationAvailable) {}

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record Earning(long bookingId, String category, String recordedBookingStatus,
            int actualMinutes, int billableMinutes, BigDecimal subtotal, BigDecimal commission,
            BigDecimal calculatedNet, OffsetDateTime calculatedAt) {}

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record EarningsPage(List<Earning> content, int page, int size, long totalElements,
            long totalPages, String dateBasis, EarningsTotals totals) {}

    private static Double number(JsonNode body, String field) {
        JsonNode node = body.get(field);
        if (node == null || !node.isNumber() || !Double.isFinite(node.doubleValue())) {
            throw invalid(field, "A finite number is required");
        }
        return node.doubleValue();
    }

    private static void fields(JsonNode body, Set<String> allowed) {
        if (body == null || !body.isObject()) throw invalid("body", "A JSON object is required");
        body.fieldNames().forEachRemaining(field -> {
            if (!allowed.contains(field)) throw invalid("body", "Unknown or protected property");
        });
    }

    private static ApiException invalid(String field, String message) {
        return new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", "Request validation failed",
                List.of(new ApiFieldError(field, message)));
    }
}
