package com.dosth.backend.service.gateway;

import com.dosth.backend.config.PaymentProperties;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(name = "payment.gateway.provider", havingValue = "mock", matchIfMissing = true)
public class MockPaymentGateway implements PaymentGateway {

    private static final Logger log = LoggerFactory.getLogger(MockPaymentGateway.class);

    private final PaymentProperties properties;
    private final ObjectMapper objectMapper;
    private final Map<String, GatewayPaymentDetails> mockPayments = new ConcurrentHashMap<>();

    public MockPaymentGateway(PaymentProperties properties, ObjectMapper objectMapper) {
        this.properties = properties;
        this.objectMapper = objectMapper;
    }

    @Override
    public GatewayOrder createOrder(CreateOrderCommand command) {
        String orderId = "order_mock_" + UUID.randomUUID().toString().replace("-", "");
        return new GatewayOrder(orderId, command.amountPaise(), command.currency(), "created");
    }

    @Override
    public boolean verifyWebhookSignature(byte[] rawBody, String signatureHeader) {
        if (rawBody == null || signatureHeader == null || signatureHeader.isBlank()) {
            return false;
        }

        String secret = properties.getMock().getWebhookSecret();
        if (secret == null || secret.isBlank()) {
            return false;
        }

        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            byte[] computed = mac.doFinal(rawBody);
            String computedHex = HexFormat.of().formatHex(computed);
            return MessageDigest.isEqual(
                    computedHex.getBytes(StandardCharsets.UTF_8),
                    signatureHeader.trim().getBytes(StandardCharsets.UTF_8)
            );
        } catch (Exception e) {
            log.error("Failed to compute HMAC-SHA256 signature for mock webhook", e);
            return false;
        }
    }

    @Override
    public ParsedWebhookEvent parseWebhook(byte[] rawBody, Map<String, String> headers) {
        String rawPayload = new String(rawBody, StandardCharsets.UTF_8);
        String eventId = findHeaderIgnoreCase(headers, "X-Razorpay-Event-Id");
        if (eventId == null || eventId.isBlank()) {
            eventId = sha256Hex(rawBody);
        }

        try {
            JsonNode root = objectMapper.readTree(rawBody);
            String eventType = root.hasNonNull("event") ? root.get("event").asText() : "payment.captured";

            GatewayPaymentDetails details = null;
            JsonNode paymentEntity = root.path("payload").path("payment").path("entity");
            if (!paymentEntity.isMissingNode() && !paymentEntity.isNull()) {
                String paymentId = paymentEntity.path("id").asText(null);
                String orderId = paymentEntity.path("order_id").asText(null);
                long amount = paymentEntity.path("amount").asLong(0L);
                String currency = paymentEntity.path("currency").asText("INR");
                String status = paymentEntity.path("status").asText("captured");
                String method = paymentEntity.path("method").asText("upi");
                Long fee = paymentEntity.hasNonNull("fee") ? paymentEntity.path("fee").asLong() : null;
                Long tax = paymentEntity.hasNonNull("tax") ? paymentEntity.path("tax").asLong() : null;
                String errorDescription = paymentEntity.path("error_description").asText(null);

                details = new GatewayPaymentDetails(
                        paymentId, orderId, amount, currency, status, method, fee, tax, errorDescription
                );
                if (paymentId != null) {
                    mockPayments.put(paymentId, details);
                }
            }

            return new ParsedWebhookEvent(eventId, eventType, details, rawPayload);
        } catch (Exception e) {
            throw new IllegalArgumentException("Invalid mock webhook JSON payload", e);
        }
    }

    @Override
    public Optional<GatewayPaymentDetails> fetchPaymentDetails(String gatewayPaymentId) {
        if (gatewayPaymentId == null) {
            return Optional.empty();
        }
        return Optional.ofNullable(mockPayments.get(gatewayPaymentId));
    }

    @Override
    public String providerName() {
        return "mock";
    }

    @Override
    public String publicKeyId() {
        return null;
    }

    private static String findHeaderIgnoreCase(Map<String, String> headers, String targetName) {
        if (headers == null || targetName == null) {
            return null;
        }
        for (Map.Entry<String, String> entry : headers.entrySet()) {
            if (entry.getKey() != null && entry.getKey().equalsIgnoreCase(targetName)) {
                return entry.getValue();
            }
        }
        return null;
    }

    private String sha256Hex(byte[] data) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(data));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 not available", e);
        }
    }
}
