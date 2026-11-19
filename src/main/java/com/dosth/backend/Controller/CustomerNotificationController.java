package com.dosth.backend.Controller;

import com.dosth.backend.dto.CustomerMobileDtos.CustomerNotificationResponse;
import com.dosth.backend.dto.CustomerMobileDtos.CustomerPageResponse;
import com.dosth.backend.dto.CustomerMobileDtos.DeviceRegistrationRequest;
import com.dosth.backend.service.CustomerNotificationService;
import jakarta.validation.Valid;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1")
public class CustomerNotificationController {

    private final CustomerNotificationService notificationService;

    public CustomerNotificationController(CustomerNotificationService notificationService) {
        this.notificationService = notificationService;
    }

    @GetMapping("/notifications")
    public ResponseEntity<CustomerPageResponse<CustomerNotificationResponse>> listNotifications(
            @AuthenticationPrincipal Jwt jwt,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size
    ) {
        Long customerId = Long.valueOf(jwt.getSubject());
        return ResponseEntity.ok(notificationService.listNotifications(customerId, page, size));
    }

    @PutMapping("/me/devices/{installationId}")
    public ResponseEntity<Void> registerDevice(
            @AuthenticationPrincipal Jwt jwt,
            @PathVariable String installationId,
            @Valid @RequestBody DeviceRegistrationRequest request
    ) {
        Long customerId = Long.valueOf(jwt.getSubject());
        notificationService.registerDevice(customerId, installationId, request);
        return ResponseEntity.ok().build();
    }
}
