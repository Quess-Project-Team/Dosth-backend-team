package com.dosth.backend.dto;

import jakarta.validation.constraints.*;
import java.time.Instant;
import java.util.List;

public final class MapsDtos {
    private MapsDtos(){}
    public record AutocompleteRequest(@NotBlank @Size(min=3,max=200) String input){}
    public record GeocodeRequest(@NotBlank @Size(min=3,max=500) String address){}
    public record Coordinates(@NotNull @DecimalMin("-90") @DecimalMax("90") Double latitude,
            @NotNull @DecimalMin("-180") @DecimalMax("180") Double longitude){}
    public record Prediction(String placeId,String text){}
    public record Attribution(String provider,String uri){}
    public record Place(String placeId,String formattedAddress,Coordinates location,List<Attribution> attributions){}
    public record Predictions(String provider,List<Prediction> suggestions,String resultStatus){}
    public record Places(String provider,List<Place> results,boolean ambiguous,String resultStatus){}
    public record RoadRoute(double distanceMeters,double durationSeconds,String encodedPolyline){}
    public record BookingRoute(String provider,String distanceType,double distanceMeters,Double durationSeconds,
            String encodedPolyline,int assignmentGeneration,boolean locationFresh,Instant calculatedAt,String degradedReason){}
}
