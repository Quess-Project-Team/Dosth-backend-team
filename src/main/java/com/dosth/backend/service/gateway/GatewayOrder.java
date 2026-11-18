package com.dosth.backend.service.gateway;

public record GatewayOrder(
        String orderId,
        long amountPaise,
        String currency,
        String status
) {
}
