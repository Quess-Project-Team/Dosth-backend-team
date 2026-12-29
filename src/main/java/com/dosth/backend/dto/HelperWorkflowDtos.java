package com.dosth.backend.dto;

import com.dosth.backend.service.DisputeRules;
import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.databind.JsonNode;
import com.dosth.backend.common.exception.ApiException;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import org.springframework.http.HttpStatus;

public final class HelperWorkflowDtos {
    private HelperWorkflowDtos(){}
    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record Booking(long id,long customerId,Long helperId,long categoryId,String category,String bookingType,
            String status,String address,double latitude,double longitude,Instant scheduledAt,BigDecimal estimatedHours,
            BigDecimal hourlyRate,Instant startedAt,Instant endedAt,int assignmentGeneration,JsonNode dynamicPricing){
        public Booking(long id,long customerId,Long helperId,long categoryId,String category,String bookingType,
            String status,String address,double latitude,double longitude,Instant scheduledAt,BigDecimal estimatedHours,
            BigDecimal hourlyRate,Instant startedAt,Instant endedAt,int assignmentGeneration){this(id,customerId,helperId,categoryId,category,bookingType,status,address,latitude,longitude,scheduledAt,estimatedHours,hourlyRate,startedAt,endedAt,assignmentGeneration,null);}
        public Booking(long id,long customerId,Long helperId,long categoryId,String category,String bookingType,String status,
                String address,double latitude,double longitude,Instant scheduledAt,BigDecimal estimatedHours,BigDecimal hourlyRate,
                Instant startedAt,Instant endedAt){this(id,customerId,helperId,categoryId,category,bookingType,status,address,latitude,longitude,scheduledAt,estimatedHours,hourlyRate,startedAt,endedAt,0);}
    }
    public record Page<T>(List<T> content,int page,int size,long totalElements,String dateBasis,String zone,java.time.LocalDate from,java.time.LocalDate to){
        public Page(List<T> content,int page,int size,long totalElements){this(content,page,size,totalElements,null,null,null,null);}
    }
    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record OfferDecision(long bookingId,String status,Instant respondedAt,Instant serverTime){}
    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record Offer(long id,long bookingId,String status,Instant createdAt,Instant expiresAt,
            String category,BigDecimal estimatedHours,BigDecimal estimateAmount,Double latitude,Double longitude,
            String bookingType,Instant scheduledAt,List<com.dosth.backend.service.HelperBookingReadSupport.Task> tasks,
            com.dosth.backend.service.HelperBookingReadSupport.PricePreview pricePreview,
            String locationVisibility,Instant serverTime,long expiresInSeconds,boolean futureCommitmentRequired,
            String assignmentMode){
        public Offer(long id,long bookingId,String status,Instant createdAt,Instant expiresAt,
                String category,BigDecimal estimatedHours,BigDecimal estimateAmount,Double latitude,Double longitude,
                String bookingType,Instant scheduledAt,List<com.dosth.backend.service.HelperBookingReadSupport.Task> tasks,
                com.dosth.backend.service.HelperBookingReadSupport.PricePreview pricePreview,
                String locationVisibility,Instant serverTime,long expiresInSeconds,boolean futureCommitmentRequired){
            this(id,bookingId,status,createdAt,expiresAt,category,estimatedHours,estimateAmount,latitude,longitude,
                    bookingType,scheduledAt,tasks,pricePreview,locationVisibility,serverTime,expiresInSeconds,
                    futureCommitmentRequired,"AUTOMATIC");
        }
    }
    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record Window(@NotNull Instant startsAt,@NotNull Instant endsAt,@NotBlank String zoneId){}
    public record Windows(@NotNull @Size(max=100) List<@Valid Window> windows){}
    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record WindowPreferences(List<Window> windows,boolean availabilityConfigured){}
    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record ServiceAreaPreference(
            @NotNull @DecimalMin("-90.0") @DecimalMax("90.0") Double latitude,
            @NotNull @DecimalMin("-180.0") @DecimalMax("180.0") Double longitude,
            @NotNull @Min(250) @Max(100000) Integer radiusMeters,
            @NotNull Instant validFrom,Instant validUntil,@NotNull Boolean active) {}
    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record ServiceAreas(@NotNull @Size(max=100) List<@NotNull @Valid ServiceAreaPreference> areas) {}
    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record ServiceAreaView(long id,double latitude,double longitude,int radiusMeters,Instant validFrom,
            Instant validUntil,boolean active) {}
    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record Reconfirmation(@NotNull Boolean available,@NotNull @Min(0) Integer expectedGeneration){}
    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record ReconfirmationResult(long bookingId,int assignmentGeneration,String status,Instant respondedAt,
            Instant responseDeadline,Instant readinessDueAt){}
    public record Start(@NotBlank @Pattern(regexp="[0-9]{6}") String code){
        @JsonCreator(mode=JsonCreator.Mode.DELEGATING)
        public static Start parse(JsonNode body){
            if(body==null||!body.isObject()||!body.path("code").isTextual())
                throw new ApiException(HttpStatus.BAD_REQUEST,"VALIDATION_ERROR","Job code must be a six-digit string",
                    List.of(new ApiFieldError("code","Use exactly six numeric digits as a string")));
            return new Start(body.get("code").textValue());
        }
        @Override public String toString(){return "Start[REDACTED]";}
    }
    public record Overtime(@Min(30) @Max(1440) int minutes){}
    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record OvertimeResult(long id,long bookingId,int minutes,String status,Instant expiresAt){}
    public record Rating(@Min(1) @Max(5) int score,@Size(max=2000) String comment){}
    public record Dispute(
            @NotBlank @Size(max=2000) String description,
            @Pattern(regexp=DisputeRules.CATEGORY_REGEX,message=DisputeRules.INVALID_CATEGORY_MESSAGE) String category
    ){
        public Dispute(String description){this(description,null);}
    }
    public record Cancel(@NotBlank @Size(max=500) String reason){}
    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record AssignmentCancellation(@NotBlank @Size(max=500) String reason,@NotNull @Min(0) Integer expectedGeneration,
            @NotBlank @Pattern(regexp="NORMAL|EXCEPTIONAL|CUSTOMER_NO_SHOW") String kind){}
    public record Device(@NotBlank @Pattern(regexp="ANDROID|IOS") String platform,
            @Size(max=2048) String token,@NotNull Boolean active){
        @Override public String toString(){return "Device[REDACTED]";}
    }
    public record DeviceResult(String installationId,String platform,boolean active){}
    public record Created(long id){}
    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record Event(long eventId,long recipientUserId,long bookingId,String type,Instant occurredAt,
            Instant serverTime,int schemaVersion,String reconcilePath,String deliverySemantics,int assignmentGeneration){
        public Event(long eventId,long recipientUserId,long bookingId,String type,Instant occurredAt){
            this(eventId,recipientUserId,bookingId,type,occurredAt,0);
        }
        public Event(long eventId,long recipientUserId,long bookingId,String type,Instant occurredAt,int assignmentGeneration){
            this(eventId,recipientUserId,bookingId,type,occurredAt,Instant.now(),1,
                type.startsWith("dispatch.")||type.equals("assignment.cancelled")?"/api/v1/helpers/me/job-requests":"/api/v1/bookings/"+bookingId,
                "AT_LEAST_ONCE_REST_AUTHORITATIVE",assignmentGeneration);
        }
    }
}
