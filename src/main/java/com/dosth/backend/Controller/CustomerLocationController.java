package com.dosth.backend.Controller;

import com.dosth.backend.dto.CustomerMobileDtos.LocationValidationRequest;
import com.dosth.backend.dto.CustomerMobileDtos.LocationValidationResponse;
import com.dosth.backend.service.CustomerLocationService;
import jakarta.validation.Valid;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/locations")
public class CustomerLocationController {

    private final CustomerLocationService locationService;

    public CustomerLocationController(CustomerLocationService locationService) {
        this.locationService = locationService;
    }

    @PostMapping("/validate")
    public ResponseEntity<LocationValidationResponse> validateLocation(
            @Valid @RequestBody LocationValidationRequest request
    ) {
        return ResponseEntity.ok(locationService.validateLocation(request));
    }
}
