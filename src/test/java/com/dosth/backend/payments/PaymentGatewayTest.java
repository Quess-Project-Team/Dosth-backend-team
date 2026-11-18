package com.dosth.backend.payments;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withServerError;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import com.dosth.backend.config.PaymentProperties;
import com.dosth.backend.service.gateway.CreateOrderCommand;
import com.dosth.backend.service.gateway.GatewayOrder;
import com.dosth.backend.service.gateway.GatewayPaymentDetails;
import com.dosth.backend.service.gateway.MockPaymentGateway;
import com.dosth.backend.service.gateway.ParsedWebhookEvent;
import com.dosth.backend.service.gateway.PaymentGatewayUnavailableException;
import com.dosth.backend.service.gateway.RazorpayPaymentGateway;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Map;
import java.util.Optional;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;

class PaymentGatewayTest {

    private final ObjectMapper objectMapper = new ObjectMapper();
    private PaymentProperties properties;

    @BeforeEach
    void setUp() {
        properties = new PaymentProperties();
        properties.getMock().setWebhookSecret("test_mock_secret");
        properties.getRazorpay().setKeyId("rzp_test_key");
        properties.getRazorpay().setKeySecret("rzp_test_secret");
        properties.getRazorpay().setWebhookSecret("test_razorpay_secret");
        properties.getRazorpay().setBaseUrl("https://api.razorpay.com/v1");
    }

    private String computeHmacHex(byte[] body, String secret) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        return HexFormat.of().formatHex(mac.doFinal(body));
    }

    @Test
    @DisplayName("MockPaymentGateway generates deterministic orders and verifies HMAC signatures")
    void testMockPaymentGateway() throws Exception {
        MockPaymentGateway mockGateway = new MockPaymentGateway(properties, objectMapper);

        GatewayOrder order = mockGateway.createOrder(new CreateOrderCommand("rcpt_1", 45000L, "INR", Map.of("bookingId", 1L)));
        assertThat(order.orderId()).startsWith("order_mock_");
        assertThat(order.amountPaise()).isEqualTo(45000L);
        assertThat(order.currency()).isEqualTo("INR");

        byte[] payload = "{\"event\":\"payment.captured\"}".getBytes(StandardCharsets.UTF_8);
        String validSig = computeHmacHex(payload, "test_mock_secret");

        assertThat(mockGateway.verifyWebhookSignature(payload, validSig)).isTrue();
        assertThat(mockGateway.verifyWebhookSignature(payload, "wrong_sig")).isFalse();
        assertThat(mockGateway.verifyWebhookSignature("tampered".getBytes(), validSig)).isFalse();
        assertThat(mockGateway.verifyWebhookSignature(payload, null)).isFalse();
        assertThat(mockGateway.verifyWebhookSignature(null, validSig)).isFalse();
    }

    @Test
    @DisplayName("MockPaymentGateway parses webhook with payment entity")
    void testMockWebhookParsing() {
        MockPaymentGateway mockGateway = new MockPaymentGateway(properties, objectMapper);

        String json = """
            {
              "event": "payment.captured",
              "payload": {
                "payment": {
                  "entity": {
                    "id": "pay_mock_123",
                    "order_id": "order_mock_456",
                    "amount": 45000,
                    "currency": "INR",
                    "status": "captured",
                    "method": "upi",
                    "fee": 900,
                    "tax": 162
                  }
                }
              }
            }
            """;
        byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
        ParsedWebhookEvent event = mockGateway.parseWebhook(bytes, Map.of("X-Razorpay-Event-Id", "evt_mock_001"));

        assertThat(event.eventId()).isEqualTo("evt_mock_001");
        assertThat(event.eventType()).isEqualTo("payment.captured");
        assertThat(event.paymentDetails()).isNotNull();
        assertThat(event.paymentDetails().paymentId()).isEqualTo("pay_mock_123");
        assertThat(event.paymentDetails().orderId()).isEqualTo("order_mock_456");
        assertThat(event.paymentDetails().amountPaise()).isEqualTo(45000L);
        assertThat(event.paymentDetails().feePaise()).isEqualTo(900L);
        assertThat(event.paymentDetails().taxPaise()).isEqualTo(162L);
    }

    @Test
    @DisplayName("RazorpayPaymentGateway createOrder sends Basic Auth and maps response")
    void testRazorpayCreateOrderSuccess() {
        RestClient.Builder restClientBuilder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(restClientBuilder).build();

        RazorpayPaymentGateway gateway = new RazorpayPaymentGateway(properties, objectMapper, restClientBuilder);

        String expectedAuth = "Basic " + Base64.getEncoder().encodeToString(
                (properties.getRazorpay().getKeyId() + ":" + properties.getRazorpay().getKeySecret()).getBytes(StandardCharsets.UTF_8)
        );

        server.expect(requestTo("https://api.razorpay.com/v1/orders"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(header(HttpHeaders.AUTHORIZATION, expectedAuth))
                .andExpect(jsonPath("$.amount").value(45000))
                .andExpect(jsonPath("$.currency").value("INR"))
                .andExpect(jsonPath("$.receipt").value("rcpt_test_order"))
                .andRespond(withSuccess("""
                        {"id": "order_rzp_789", "amount": 45000, "currency": "INR", "status": "created"}
                        """, MediaType.APPLICATION_JSON));

        GatewayOrder order = gateway.createOrder(new CreateOrderCommand("rcpt_test_order", 45000L, "INR", Map.of()));
        assertThat(order.orderId()).isEqualTo("order_rzp_789");
        assertThat(order.amountPaise()).isEqualTo(45000L);
        server.verify();
    }

    @Test
    @DisplayName("RazorpayPaymentGateway maps 5xx or connection error to PaymentGatewayUnavailableException (503)")
    void testRazorpayGatewayErrorMapping() {
        RestClient.Builder restClientBuilder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(restClientBuilder).build();

        RazorpayPaymentGateway gateway = new RazorpayPaymentGateway(properties, objectMapper, restClientBuilder);

        server.expect(requestTo("https://api.razorpay.com/v1/orders"))
                .andRespond(withServerError());

        assertThatThrownBy(() -> gateway.createOrder(new CreateOrderCommand("rcpt_1", 1000L, "INR", Map.of())))
                .isInstanceOf(PaymentGatewayUnavailableException.class)
                .satisfies(ex -> {
                    assertThat(((PaymentGatewayUnavailableException) ex).getStatus()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
                    assertThat(ex.getCause()).isNotNull();
                });
        server.verify();
    }

    @Test
    @DisplayName("RazorpayPaymentGateway maps connection timeout to PaymentGatewayUnavailableException (503)")
    void testRazorpayTimeoutMapping() {
        RestClient restClient = org.mockito.Mockito.mock(RestClient.class);
        RestClient.RequestBodyUriSpec requestBodyUriSpec = org.mockito.Mockito.mock(RestClient.RequestBodyUriSpec.class);
        org.mockito.Mockito.when(restClient.post()).thenReturn(requestBodyUriSpec);
        org.mockito.Mockito.when(requestBodyUriSpec.uri(org.mockito.Mockito.anyString())).thenReturn(requestBodyUriSpec);
        org.mockito.Mockito.when(requestBodyUriSpec.body(org.mockito.Mockito.any(Object.class))).thenReturn(requestBodyUriSpec);
        org.mockito.Mockito.when(requestBodyUriSpec.retrieve()).thenThrow(new ResourceAccessException("Read timed out"));

        RazorpayPaymentGateway gateway = new RazorpayPaymentGateway(properties, objectMapper, restClient);

        assertThatThrownBy(() -> gateway.createOrder(new CreateOrderCommand("rcpt_1", 1000L, "INR", Map.of())))
                .isInstanceOf(PaymentGatewayUnavailableException.class)
                .satisfies(ex -> {
                    assertThat(((PaymentGatewayUnavailableException) ex).getStatus()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
                    assertThat(ex.getCause()).isInstanceOf(ResourceAccessException.class);
                });
    }

    @Test
    @DisplayName("RazorpayPaymentGateway verifies HMAC-SHA256 webhook signatures and rejects bad signatures")
    void testRazorpayWebhookSignatureVerification() throws Exception {
        RazorpayPaymentGateway gateway = new RazorpayPaymentGateway(properties, objectMapper, RestClient.builder());
        byte[] payload = "{\"event\":\"payment.captured\"}".getBytes(StandardCharsets.UTF_8);
        String validSig = computeHmacHex(payload, "test_razorpay_secret");

        assertThat(gateway.verifyWebhookSignature(payload, validSig)).isTrue();
        assertThat(gateway.verifyWebhookSignature(payload, "bad_signature")).isFalse();
        assertThat(gateway.verifyWebhookSignature("tampered".getBytes(), validSig)).isFalse();
        assertThat(gateway.verifyWebhookSignature(payload, null)).isFalse();
        assertThat(gateway.verifyWebhookSignature(null, validSig)).isFalse();
    }

    @Test
    @DisplayName("RazorpayPaymentGateway fetchPaymentDetails parses fee and tax, returns empty on 404")
    void testRazorpayFetchPaymentDetails() {
        RestClient.Builder restClientBuilder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(restClientBuilder).build();

        RazorpayPaymentGateway gateway = new RazorpayPaymentGateway(properties, objectMapper, restClientBuilder);

        String expectedAuth = "Basic " + Base64.getEncoder().encodeToString(
                (properties.getRazorpay().getKeyId() + ":" + properties.getRazorpay().getKeySecret()).getBytes(StandardCharsets.UTF_8)
        );

        server.expect(requestTo("https://api.razorpay.com/v1/payments/pay_123"))
                .andExpect(method(HttpMethod.GET))
                .andExpect(header(HttpHeaders.AUTHORIZATION, expectedAuth))
                .andRespond(withSuccess("""
                        {
                          "id": "pay_123",
                          "order_id": "order_456",
                          "amount": 50000,
                          "currency": "INR",
                          "status": "captured",
                          "fee": 1000,
                          "tax": 180
                        }
                        """, MediaType.APPLICATION_JSON));

        server.expect(requestTo("https://api.razorpay.com/v1/payments/pay_nonexistent"))
                .andExpect(method(HttpMethod.GET))
                .andExpect(header(HttpHeaders.AUTHORIZATION, expectedAuth))
                .andRespond(withStatus(HttpStatus.NOT_FOUND));

        Optional<GatewayPaymentDetails> details = gateway.fetchPaymentDetails("pay_123");
        assertThat(details).isPresent();
        assertThat(details.get().feePaise()).isEqualTo(1000L);
        assertThat(details.get().taxPaise()).isEqualTo(180L);

        Optional<GatewayPaymentDetails> notFound = gateway.fetchPaymentDetails("pay_nonexistent");
        assertThat(notFound).isEmpty();
        server.verify();
    }
}
