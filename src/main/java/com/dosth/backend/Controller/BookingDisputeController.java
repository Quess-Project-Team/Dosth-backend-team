package com.dosth.backend.Controller;

import com.dosth.backend.dto.BookingDisputeItemResponse;
import com.dosth.backend.service.BookingDisputeService;
import java.util.List;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Participant read endpoint for disputes raised on a booking, active regardless of helper.workflows.enabled.
 */
@RestController
@RequestMapping("/api/v1/bookings")
public class BookingDisputeController {

    private final BookingDisputeService bookingDisputeService;

    public BookingDisputeController(BookingDisputeService bookingDisputeService) {
        this.bookingDisputeService = bookingDisputeService;
    }

    @GetMapping("/{id}/disputes")
    public ResponseEntity<List<BookingDisputeItemResponse>> listMyDisputes(
            Authentication authentication,
            @PathVariable("id") Long bookingId
    ) {
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(bookingDisputeService.listOwnDisputes(authentication, bookingId));
    }
}
