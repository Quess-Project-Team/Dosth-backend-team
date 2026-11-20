package com.dosth.backend.Controller;

import com.dosth.backend.dto.CustomerMobileDtos.DeviceRegistrationRequest;
import com.dosth.backend.service.CustomerNotificationService;
import jakarta.validation.Valid;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/me/devices")
@ConditionalOnProperty(name = "helper.workflows.enabled", havingValue = "false", matchIfMissing = true)
public class CustomerDeviceController {

    private final CustomerNotificationService notificationService;

    public CustomerDeviceController(CustomerNotificationService notificationService) {
        this.notificationService = notificationService;
    }

    @PutMapping("/{installationId}")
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
