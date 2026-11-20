package com.dosth.backend.Controller;

import com.dosth.backend.dto.CustomerMobileDtos.CustomerProfileResponse;
import com.dosth.backend.dto.CustomerMobileDtos.CustomerProfileUpdateRequest;
import com.dosth.backend.service.CustomerProfileService;
import jakarta.validation.Valid;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/customers/me")
public class CustomerProfileController {

    private final CustomerProfileService profileService;

    public CustomerProfileController(CustomerProfileService profileService) {
        this.profileService = profileService;
    }

    @GetMapping
    public ResponseEntity<CustomerProfileResponse> getProfile(@AuthenticationPrincipal Jwt jwt) {
        Long customerId = Long.valueOf(jwt.getSubject());
        return ResponseEntity.ok(profileService.getProfile(customerId));
    }

    @PatchMapping
    public ResponseEntity<CustomerProfileResponse> updateProfile(
            @AuthenticationPrincipal Jwt jwt,
            @Valid @RequestBody CustomerProfileUpdateRequest request
    ) {
        Long customerId = Long.valueOf(jwt.getSubject());
        return ResponseEntity.ok(profileService.updateProfile(customerId, request));
    }
}
