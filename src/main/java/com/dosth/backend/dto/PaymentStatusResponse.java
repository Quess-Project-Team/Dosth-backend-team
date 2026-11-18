package com.dosth.backend.dto;

import java.math.BigDecimal;
import java.time.Instant;

public record PaymentStatusResponse(
        Long paymentId,
        Long bookingId,
        String status,
        String gatewayOrderId,
        String gatewayPaymentId,
        BigDecimal amount,
        String currency,
        String bookingStatus,
        Instant paidAt
) {
}
