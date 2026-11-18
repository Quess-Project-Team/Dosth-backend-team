package com.dosth.backend.service.gateway;

public record GatewayPaymentDetails(
        String paymentId,
        String orderId,
        long amountPaise,
        String currency,
        String status,
        String method,
        Long feePaise,
        Long taxPaise,
        String errorDescription
) {
}
