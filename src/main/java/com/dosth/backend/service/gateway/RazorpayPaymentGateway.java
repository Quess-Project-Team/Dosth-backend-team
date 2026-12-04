package com.dosth.backend.service.gateway;

import com.dosth.backend.config.PaymentProperties;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.Base64;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;

@Component
@ConditionalOnProperty(name = "payment.gateway.provider", havingValue = "razorpay")
public class RazorpayPaymentGateway implements PaymentGateway {

    private static final Logger log = LoggerFactory.getLogger(RazorpayPaymentGateway.class);

    private final PaymentProperties properties;
    private final ObjectMapper objectMapper;
    private final RestClient restClient;

    @Autowired
    public RazorpayPaymentGateway(
            PaymentProperties properties,
            ObjectMapper objectMapper,
            RestClient.Builder restClientBuilder
    ) {
        this(properties, objectMapper, buildRestClient(properties, restClientBuilder));
    }

    public RazorpayPaymentGateway(
            PaymentProperties properties,
            ObjectMapper objectMapper,
            RestClient restClient
    ) {
        this.properties = properties;
        this.objectMapper = objectMapper;
        this.restClient = restClient;
    }

    private static RestClient buildRestClient(PaymentProperties properties, RestClient.Builder restClientBuilder) {
        PaymentProperties.Razorpay config = properties.getRazorpay();

        String authHeader = "Basic " + Base64.getEncoder().encodeToString(
                (config.getKeyId() + ":" + config.getKeySecret()).getBytes(StandardCharsets.UTF_8)
        );

        RestClient.Builder configuredBuilder = restClientBuilder
                .baseUrl(config.getBaseUrl())
                .defaultHeader(HttpHeaders.AUTHORIZATION, authHeader)
                .defaultHeader(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE);

        if (!hasCustomMockRequestFactory(restClientBuilder)) {
            SimpleClientHttpRequestFactory requestFactory = new SimpleClientHttpRequestFactory();
            requestFactory.setConnectTimeout(Duration.ofMillis(Math.max(1, config.getConnectTimeoutMs())));
            requestFactory.setReadTimeout(Duration.ofMillis(Math.max(1, config.getReadTimeoutMs())));
            configuredBuilder = configuredBuilder.requestFactory(requestFactory);
        }

        return configuredBuilder.build();
    }

    private static boolean hasCustomMockRequestFactory(RestClient.Builder builder) {
        try {
            Field field = builder.getClass().getDeclaredField("requestFactory");
            field.setAccessible(true);
            Object factory = field.get(builder);
            return factory != null && factory.getClass().getSimpleName().contains("Mock");
        } catch (Exception ignored) {
            return false;
        }
    }

    @Override
    public GatewayOrder createOrder(CreateOrderCommand command) {
        Map<String, Object> requestBody = new LinkedHashMap<>();
        requestBody.put("amount", command.amountPaise());
        requestBody.put("currency", command.currency());
        requestBody.put("receipt", command.receipt());
        if (command.notes() != null && !command.notes().isEmpty()) {
            requestBody.put("notes", command.notes());
        }

        try {
            String response = restClient.post()
                    .uri("/orders")
                    .body(requestBody)
                    .retrieve()
                    .body(String.class);

            JsonNode root = objectMapper.readTree(response);
            String orderId = root.path("id").asText();
            long amount = root.path("amount").asLong(command.amountPaise());
            String currency = root.path("currency").asText(command.currency());
            String status = root.path("status").asText("created");

            return new GatewayOrder(orderId, amount, currency, status);
        } catch (RestClientResponseException e) {
            log.error("Razorpay order creation failed with HTTP status {}", e.getStatusCode().value());
            throw new PaymentGatewayUnavailableException("Payment gateway order creation failed", e);
        } catch (Exception e) {
            log.error("Razorpay order creation failed: {}", e.getClass().getSimpleName());
            throw new PaymentGatewayUnavailableException("Payment gateway is currently unavailable", e);
        }
    }

    @Override
    public boolean verifyWebhookSignature(byte[] rawBody, String signatureHeader) {
        if (rawBody == null || signatureHeader == null || signatureHeader.isBlank()) {
            return false;
        }

        String webhookSecret = properties.getRazorpay().getWebhookSecret();
        if (webhookSecret == null || webhookSecret.isBlank()) {
            return false;
        }

        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(webhookSecret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            byte[] computed = mac.doFinal(rawBody);
            String computedHex = HexFormat.of().formatHex(computed);
            return MessageDigest.isEqual(
                    computedHex.getBytes(StandardCharsets.UTF_8),
                    signatureHeader.trim().getBytes(StandardCharsets.UTF_8)
            );
        } catch (Exception e) {
            log.error("Failed to compute HMAC-SHA256 signature for Razorpay webhook", e);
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
            String eventType = root.path("event").asText("");

            GatewayPaymentDetails details = null;
            JsonNode paymentEntity = root.path("payload").path("payment").path("entity");
            if (!paymentEntity.isMissingNode() && !paymentEntity.isNull()) {
                String paymentId = paymentEntity.path("id").asText(null);
                String orderId = paymentEntity.path("order_id").asText(null);
                long amount = paymentEntity.path("amount").asLong(0L);
                String currency = paymentEntity.path("currency").asText("INR");
                String status = paymentEntity.path("status").asText("captured");
                String method = paymentEntity.path("method").asText(null);
                Long fee = paymentEntity.hasNonNull("fee") ? paymentEntity.path("fee").asLong() : null;
                Long tax = paymentEntity.hasNonNull("tax") ? paymentEntity.path("tax").asLong() : null;
                String errorDescription = paymentEntity.path("error_description").asText(null);

                details = new GatewayPaymentDetails(
                        paymentId, orderId, amount, currency, status, method, fee, tax, errorDescription
                );
            }

            return new ParsedWebhookEvent(eventId, eventType, details, rawPayload);
        } catch (Exception e) {
            throw new IllegalArgumentException("Invalid Razorpay webhook JSON payload", e);
        }
    }

    @Override
    public Optional<GatewayPaymentDetails> fetchPaymentDetails(String gatewayPaymentId) {
        if (gatewayPaymentId == null || gatewayPaymentId.isBlank()) {
            return Optional.empty();
        }

        try {
            String response = restClient.get()
                    .uri("/payments/{id}", gatewayPaymentId)
                    .retrieve()
                    .body(String.class);

            JsonNode paymentEntity = objectMapper.readTree(response);
            String paymentId = paymentEntity.path("id").asText(gatewayPaymentId);
            String orderId = paymentEntity.path("order_id").asText(null);
            long amount = paymentEntity.path("amount").asLong(0L);
            String currency = paymentEntity.path("currency").asText("INR");
            String status = paymentEntity.path("status").asText("captured");
            String method = paymentEntity.path("method").asText(null);
            Long fee = paymentEntity.hasNonNull("fee") ? paymentEntity.path("fee").asLong() : null;
            Long tax = paymentEntity.hasNonNull("tax") ? paymentEntity.path("tax").asLong() : null;
            String errorDescription = paymentEntity.path("error_description").asText(null);

            return Optional.of(new GatewayPaymentDetails(
                    paymentId, orderId, amount, currency, status, method, fee, tax, errorDescription
            ));
        } catch (RestClientResponseException e) {
            if (e.getStatusCode().value() == 404) {
                return Optional.empty();
            }
            log.error("Fetching payment details from Razorpay failed with HTTP status {}", e.getStatusCode().value());
            throw new PaymentGatewayUnavailableException("Failed to fetch payment details from gateway", e);
        } catch (Exception e) {
            log.error("Fetching payment details from Razorpay failed: {}", e.getClass().getSimpleName());
            throw new PaymentGatewayUnavailableException("Payment gateway unavailable while fetching payment details", e);
        }
    }

    @Override
    public String providerName() {
        return "razorpay";
    }

    @Override
    public String publicKeyId() {
        return properties.getRazorpay().getKeyId();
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
