package com.dosth.backend.Controller;

import com.dosth.backend.dto.CustomerMobileDtos.*;
import com.dosth.backend.service.CustomerBookingService;
import jakarta.validation.Valid;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;

/**
 * Handles customer booking lifecycle routes (/bookings, /bookings/{id}, /cancel, /rating, /disputes).
 * Active when helper.workflows.enabled is false (or unset), preventing AmbiguousMappingException
 * when HelperWorkflowController is activated.
 */
@RestController
@RequestMapping("/api/v1/bookings")
@ConditionalOnProperty(name = "helper.workflows.enabled", havingValue = "false", matchIfMissing = true)
public class CustomerBookingLifecycleController {

    private final CustomerBookingService bookingService;

    public CustomerBookingLifecycleController(CustomerBookingService bookingService) {
        this.bookingService = bookingService;
    }

    @GetMapping
    public ResponseEntity<CustomerPageResponse<CustomerBookingDetailResponse>> listBookings(
            @AuthenticationPrincipal Jwt jwt,
            @RequestParam(required = false) String state,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size
    ) {
        Long customerId = Long.valueOf(jwt.getSubject());
        return ResponseEntity.ok(bookingService.listBookings(customerId, state, page, size));
    }

    @GetMapping("/{id}")
    public ResponseEntity<CustomerBookingDetailResponse> getBooking(
            @AuthenticationPrincipal Jwt jwt,
            @PathVariable Long id
    ) {
        Long customerId = Long.valueOf(jwt.getSubject());
        return ResponseEntity.ok(bookingService.getBookingDetails(customerId, id));
    }

    @PostMapping("/{id}/cancel")
    public ResponseEntity<CustomerBookingDetailResponse> cancelBooking(
            @AuthenticationPrincipal Jwt jwt,
            @PathVariable Long id,
            @RequestBody(required = false) BookingCancellationRequest request
    ) {
        Long customerId = Long.valueOf(jwt.getSubject());
        return ResponseEntity.ok(bookingService.cancelBooking(customerId, id, request));
    }

    @PostMapping("/{id}/disputes")
    public ResponseEntity<Void> createDispute(
            @AuthenticationPrincipal Jwt jwt,
            @PathVariable Long id,
            @Valid @RequestBody CustomerDisputeRequest request
    ) {
        Long customerId = Long.valueOf(jwt.getSubject());
        bookingService.createDispute(customerId, id, request);
        return ResponseEntity.status(HttpStatus.CREATED).build();
    }

    @PostMapping("/{id}/rating")
    public ResponseEntity<Void> createRating(
            @AuthenticationPrincipal Jwt jwt,
            @PathVariable Long id,
            @Valid @RequestBody CustomerRatingRequest request
    ) {
        Long customerId = Long.valueOf(jwt.getSubject());
        bookingService.createRating(customerId, id, request);
        return ResponseEntity.status(HttpStatus.CREATED).build();
    }
}
