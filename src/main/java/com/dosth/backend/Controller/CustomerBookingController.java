package com.dosth.backend.Controller;

import com.dosth.backend.dto.CustomerMobileDtos.*;
import com.dosth.backend.service.CustomerBookingService;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/bookings")
public class CustomerBookingController {

    private final CustomerBookingService bookingService;

    public CustomerBookingController(CustomerBookingService bookingService) {
        this.bookingService = bookingService;
    }

    @PostMapping("/estimate")
    public ResponseEntity<BookingEstimateResponse> estimatePrice(
            @Valid @RequestBody BookingEstimateRequest request
    ) {
        return ResponseEntity.ok(bookingService.estimatePrice(request));
    }

    @PostMapping
    public ResponseEntity<CustomerBookingDetailResponse> createBooking(
            @AuthenticationPrincipal Jwt jwt,
            @Valid @RequestBody CustomerBookingCreateRequest request
    ) {
        Long customerId = Long.valueOf(jwt.getSubject());
        return ResponseEntity.status(HttpStatus.CREATED).body(bookingService.createBooking(customerId, request));
    }

    @GetMapping("/{id}/scheduled-fulfilment")
    public ResponseEntity<com.dosth.backend.service.ScheduledFulfilmentProjectionService.Progress> scheduledFulfilment(
            @AuthenticationPrincipal Jwt jwt,
            @PathVariable Long id
    ) {
        Long customerId=Long.valueOf(jwt.getSubject());
        return ResponseEntity.ok().cacheControl(org.springframework.http.CacheControl.noStore())
                .body(bookingService.getScheduledFulfilment(customerId,id));
    }

    @GetMapping("/{id}/tracking")
    public ResponseEntity<BookingTrackingResponse> getTracking(
            @AuthenticationPrincipal Jwt jwt,
            @PathVariable Long id
    ) {
        Long customerId = Long.valueOf(jwt.getSubject());
        return ResponseEntity.ok(bookingService.getTracking(customerId, id));
    }

    @GetMapping("/{id}/session")
    public ResponseEntity<CustomerJobSessionResponse> getSession(
            @AuthenticationPrincipal Jwt jwt,
            @PathVariable Long id
    ) {
        Long customerId = Long.valueOf(jwt.getSubject());
        return ResponseEntity.ok(bookingService.getSession(customerId, id));
    }

    @GetMapping("/{id}/start-code")
    public ResponseEntity<CustomerJobStartOtpResponse> getStartCode(
            @AuthenticationPrincipal Jwt jwt,
            Authentication authentication,
            @PathVariable Long id
    ) {
        Long customerId = Long.valueOf(jwt.getSubject());
        return ResponseEntity.ok().cacheControl(org.springframework.http.CacheControl.noStore()).body(bookingService.getJobStartCode(authentication, customerId, id));
    }

    @PostMapping("/{id}/start-code/regenerate")
    public ResponseEntity<CustomerJobStartOtpResponse> regenerateStartCode(@AuthenticationPrincipal Jwt jwt,Authentication authentication,@PathVariable Long id,@RequestBody(required=false) AssignmentGeneration request) {
        return ResponseEntity.ok().cacheControl(org.springframework.http.CacheControl.noStore())
                .body(bookingService.regenerateJobStartCode(authentication,Long.valueOf(jwt.getSubject()),id,request==null?null:request.expectedGeneration()));
    }
    @com.fasterxml.jackson.databind.annotation.JsonNaming(com.fasterxml.jackson.databind.PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record AssignmentGeneration(Integer expectedGeneration){}
    @PostMapping("/{id}/readiness")
    public ResponseEntity<CustomerJobStartOtpResponse> readiness(@AuthenticationPrincipal Jwt jwt,Authentication authentication,@PathVariable Long id,@RequestBody AssignmentGeneration request){
        return ResponseEntity.ok().cacheControl(org.springframework.http.CacheControl.noStore())
                .body(bookingService.confirmReadiness(authentication,Long.valueOf(jwt.getSubject()),id,request.expectedGeneration()));
    }

    @GetMapping("/{id}/overtime-request")
    public ResponseEntity<CustomerOvertimeResponse> getPendingOvertime(
            @AuthenticationPrincipal Jwt jwt,
            @PathVariable Long id
    ) {
        Long customerId = Long.valueOf(jwt.getSubject());
        return ResponseEntity.ok(bookingService.getPendingOvertime(customerId, id));
    }

    @PostMapping("/{id}/overtime/approve")
    public ResponseEntity<Void> approveOvertime(
            @AuthenticationPrincipal Jwt jwt,
            Authentication authentication,
            @PathVariable Long id
    ) {
        Long customerId = Long.valueOf(jwt.getSubject());
        bookingService.decideOvertime(authentication, customerId, id, true);
        return ResponseEntity.ok().build();
    }

    @PostMapping("/{id}/overtime/decline")
    public ResponseEntity<Void> declineOvertime(
            @AuthenticationPrincipal Jwt jwt,
            Authentication authentication,
            @PathVariable Long id
    ) {
        Long customerId = Long.valueOf(jwt.getSubject());
        bookingService.decideOvertime(authentication, customerId, id, false);
        return ResponseEntity.ok().build();
    }
}
