package com.dosth.backend.service.gateway;

import java.util.Map;
import java.util.Optional;

public interface PaymentGateway {

    GatewayOrder createOrder(CreateOrderCommand command);

    boolean verifyWebhookSignature(byte[] rawBody, String signatureHeader);

    ParsedWebhookEvent parseWebhook(byte[] rawBody, Map<String, String> headers);

    Optional<GatewayPaymentDetails> fetchPaymentDetails(String gatewayPaymentId);

    String providerName();

    String publicKeyId();
}
