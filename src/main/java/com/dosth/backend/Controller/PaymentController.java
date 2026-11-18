package com.dosth.backend.Controller;

import com.dosth.backend.dto.CreatePaymentOrderRequest;
import com.dosth.backend.dto.PaymentOrderResponse;
import com.dosth.backend.dto.PaymentStatusResponse;
import com.dosth.backend.service.PaymentService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import java.io.IOException;
import java.util.Collections;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@Validated
@RestController
@RequestMapping("/api/v1/payments")
public class PaymentController {

    private final PaymentService paymentService;

    public PaymentController(PaymentService paymentService) {
        this.paymentService = paymentService;
    }

    @PostMapping("/order")
    public ResponseEntity<PaymentOrderResponse> createOrder(
            @AuthenticationPrincipal Jwt jwt,
            @Valid @RequestBody CreatePaymentOrderRequest request
    ) {
        Long customerUserId = Long.valueOf(jwt.getSubject());
        PaymentOrderResponse response = paymentService.createOrder(customerUserId, request.bookingId());
        return ResponseEntity.status(HttpStatus.CREATED).body(response);
    }

    @PostMapping("/webhook")
    public ResponseEntity<Map<String, String>> handleWebhook(HttpServletRequest request) throws IOException {
        byte[] rawBody = request.getInputStream().readAllBytes();

        Map<String, String> headers = new HashMap<>();
        Enumeration<String> headerNames = request.getHeaderNames();
        if (headerNames != null) {
            while (headerNames.hasMoreElements()) {
                String headerName = headerNames.nextElement();
                headers.put(headerName, request.getHeader(headerName));
            }
        }

        paymentService.handleWebhook(rawBody, headers);
        return ResponseEntity.ok(Map.of("status", "ok"));
    }

    @PostMapping("/verify")
    public ResponseEntity<PaymentStatusResponse> verifyPayment(
            @AuthenticationPrincipal Jwt jwt,
            @RequestParam(required = false) Long paymentId,
            @RequestParam(required = false) String orderId
    ) {
        Long customerUserId = Long.valueOf(jwt.getSubject());
        PaymentStatusResponse response = paymentService.verifyPaymentStatus(customerUserId, paymentId, orderId);
        return ResponseEntity.ok(response);
    }
}
