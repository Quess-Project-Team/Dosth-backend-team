package com.dosth.backend.Controller;

import com.dosth.backend.dto.AdminBookingDetailResponse;
import com.dosth.backend.dto.AdminBookingPageResponse;
import com.dosth.backend.service.AdminBookingService;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import java.time.LocalDate;
import java.util.List;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.ResponseEntity;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@Validated
@RestController
@RequestMapping("/api/v1/admin/bookings")
public class AdminBookingController {

    private final AdminBookingService adminBookingService;

    public AdminBookingController(AdminBookingService adminBookingService) {
        this.adminBookingService = adminBookingService;
    }

    @GetMapping
    public ResponseEntity<AdminBookingPageResponse> listBookings(
            @RequestParam(defaultValue = "0") @Min(0) int page,
            @RequestParam(defaultValue = "20") @Min(1) @Max(100) int size,
            @RequestParam(required = false) List<String> status,
            @RequestParam(required = false) String bookingType,
            @RequestParam(required = false) Long categoryId,
            @RequestParam(required = false) Long customerId,
            @RequestParam(required = false) Long helperId,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate createdFrom,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate createdTo,
            @RequestParam(required = false) String q,
            @RequestParam(required = false, defaultValue = "createdAt") String sortBy,
            @RequestParam(required = false, defaultValue = "DESC") String direction
    ) {
        return ResponseEntity.ok(adminBookingService.listBookings(
                page, size, status, bookingType, categoryId, customerId, helperId, createdFrom, createdTo, q, sortBy, direction
        ));
    }

    @GetMapping("/{id}")
    public ResponseEntity<AdminBookingDetailResponse> getBooking(@PathVariable("id") Long id) {
        return ResponseEntity.ok(adminBookingService.getBookingDetail(id));
    }
}
