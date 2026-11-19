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
        return ResponseEntity.ok(bookingService.getJobStartCode(authentication, customerId, id));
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
