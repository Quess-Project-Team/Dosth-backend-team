package com.dosth.backend.Controller;

import com.dosth.backend.dto.BookingBillResponse;
import com.dosth.backend.service.PaymentService;
import java.util.Collection;
import java.util.List;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/bookings")
public class BookingBillController {

    private final PaymentService paymentService;

    public BookingBillController(PaymentService paymentService) {
        this.paymentService = paymentService;
    }

    @GetMapping("/{id}/bill")
    public ResponseEntity<BookingBillResponse> getBill(
            @AuthenticationPrincipal Jwt jwt,
            @PathVariable("id") Long bookingId
    ) {
        Long userId = Long.valueOf(jwt.getSubject());
        String role = "CUSTOMER";
        Object rolesObj = jwt.getClaim("roles");
        if (rolesObj instanceof Collection<?> roles) {
            if (roles.contains("ADMIN")) {
                role = "ADMIN";
            } else if (roles.contains("HELPER")) {
                role = "HELPER";
            }
        }

        BookingBillResponse response = paymentService.getBillForUser(userId, role, bookingId);
        return ResponseEntity.ok(response);
    }
}
