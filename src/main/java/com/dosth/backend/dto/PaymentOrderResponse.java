package com.dosth.backend.dto;

import java.math.BigDecimal;

public record PaymentOrderResponse(
        Long paymentId,
        Long bookingId,
        String provider,
        String orderId,
        BigDecimal amount,
        long amountPaise,
        String currency,
        String keyId,
        String status
) {
}
