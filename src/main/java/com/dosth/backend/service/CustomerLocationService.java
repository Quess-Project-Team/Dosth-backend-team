package com.dosth.backend.service;

import com.dosth.backend.common.exception.ApiException;
import com.dosth.backend.dto.CustomerMobileDtos.LocationValidationRequest;
import com.dosth.backend.dto.CustomerMobileDtos.LocationValidationResponse;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;

@Service
public class CustomerLocationService {

    // General operational zone bounds (e.g. Metro regions / default serviceable area)
    // India geographic envelope approx: Lat 8.0 to 37.0, Lng 68.0 to 97.5
    private static final BigDecimal INDIA_MIN_LAT = new BigDecimal("8.0");
    private static final BigDecimal INDIA_MAX_LAT = new BigDecimal("37.5");
    private static final BigDecimal INDIA_MIN_LNG = new BigDecimal("68.0");
    private static final BigDecimal INDIA_MAX_LNG = new BigDecimal("97.5");

    public LocationValidationResponse validateLocation(LocationValidationRequest request) {
        if (request == null || request.latitude() == null || request.longitude() == null) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_COORDINATES", "Latitude and longitude are required");
        }

        BigDecimal lat = request.latitude();
        BigDecimal lng = request.longitude();

        if (lat.compareTo(new BigDecimal("-90")) < 0 || lat.compareTo(new BigDecimal("90")) > 0) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_COORDINATES", "Latitude must be between -90 and 90");
        }
        if (lng.compareTo(new BigDecimal("-180")) < 0 || lng.compareTo(new BigDecimal("180")) > 0) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_COORDINATES", "Longitude must be between -180 and 180");
        }

        boolean withinCoverage = lat.compareTo(INDIA_MIN_LAT) >= 0 && lat.compareTo(INDIA_MAX_LAT) <= 0
                && lng.compareTo(INDIA_MIN_LNG) >= 0 && lng.compareTo(INDIA_MAX_LNG) <= 0;

        if (withinCoverage) {
            return new LocationValidationResponse(
                    true,
                    "ZONE_METRO_DEFAULT",
                    "Location is within active DOSTH service coverage",
                    lat,
                    lng
            );
        } else {
            return new LocationValidationResponse(
                    false,
                    "OUT_OF_COVERAGE",
                    "Service is not yet available at the specified location",
                    lat,
                    lng
            );
        }
    }
}
