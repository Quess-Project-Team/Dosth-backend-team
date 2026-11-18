package com.dosth.backend.dto;

import java.math.BigDecimal;
import java.time.Instant;

public record AdminPaymentResponse(
        Long id,
        Long bookingId,
        String gateway,
        String gatewayOrderId,
        String gatewayPaymentId,
        BigDecimal amount,
        String currency,
        String status,
        String method,
        BigDecimal feeAmount,
        BigDecimal feeTaxAmount,
        String feeSource,
        String failureReason,
        Instant paidAt,
        Instant createdAt
) {
}
