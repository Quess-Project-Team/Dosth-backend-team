package com.dosth.backend.service.gateway;

public record ParsedWebhookEvent(
        String eventId,
        String eventType,
        GatewayPaymentDetails paymentDetails,
        String rawPayload
) {
}
