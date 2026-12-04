package com.dosth.backend.payments;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.dosth.backend.common.exception.ApiException;
import com.dosth.backend.config.PaymentProperties;
import com.dosth.backend.service.BillService;
import com.dosth.backend.service.PaymentService;
import com.dosth.backend.service.gateway.CreateOrderCommand;
import com.dosth.backend.service.gateway.GatewayOrder;
import com.dosth.backend.service.gateway.GatewayPaymentDetails;
import com.dosth.backend.service.gateway.ParsedWebhookEvent;
import com.dosth.backend.service.gateway.PaymentGateway;
import com.dosth.backend.service.gateway.PaymentGatewayUnavailableException;
import com.dosth.backend.service.gateway.RazorpayPaymentGateway;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import java.io.OutputStream;
import java.math.BigDecimal;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.client.RestClient;

@SpringBootTest
@AutoConfigureMockMvc
class PaymentHardeningIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private JwtEncoder jwtEncoder;

    @Autowired
    private PaymentProperties paymentProperties;

    @Autowired
    private BillService billService;

    @Autowired
    private PlatformTransactionManager transactionManager;

    @Value("${jwt.issuer:dosth-backend}")
    private String issuer;

    @Value("${jwt.app-audience:dosth-app}")
    private String appAudience;

    @Value("${jwt.audience:dosth-admin}")
    private String adminAudience;

    private final List<Long> createdBookingIds = new ArrayList<>();
    private final List<Long> createdUserIds = new ArrayList<>();
    private final List<Long> createdCategoryIds = new ArrayList<>();
    private final List<String> createdWebhookEventIds = new ArrayList<>();

    private Long categoryId;
    private Long customerUserId;
    private Long otherCustomerUserId;
    private Long helperUserId;

    @BeforeEach
    void setUp() {
        String catName = "PayHardCat_" + UUID.randomUUID().toString().replace("-", "").substring(0, 10);
        categoryId = jdbcTemplate.queryForObject(
                "INSERT INTO categories (name, description, active) VALUES (?, 'Test', true) RETURNING id",
                Long.class, catName
        );
        createdCategoryIds.add(categoryId);

        customerUserId = createUser("CUSTOMER");
        otherCustomerUserId = createUser("CUSTOMER");
        helperUserId = createUser("HELPER");

        jdbcTemplate.update(
                "INSERT INTO helper_profiles (user_id, full_name, approval_status) VALUES (?, 'Test Helper', CAST('APPROVED' AS helper_approval_status))",
                helperUserId
        );
    }

    @AfterEach
    void tearDown() {
        for (String eventId : createdWebhookEventIds) {
            jdbcTemplate.update("DELETE FROM payment_webhook_events WHERE event_id = ?", eventId);
        }
        createdWebhookEventIds.clear();

        for (Long bookingId : createdBookingIds) {
            jdbcTemplate.update("DELETE FROM ledger_entries WHERE booking_id = ?", bookingId);
            jdbcTemplate.update("DELETE FROM payments WHERE booking_id = ?", bookingId);
            jdbcTemplate.update("DELETE FROM billing_records WHERE booking_id = ?", bookingId);
            jdbcTemplate.update("DELETE FROM job_sessions WHERE booking_id = ?", bookingId);
            jdbcTemplate.update("DELETE FROM booking_events WHERE booking_id = ?", bookingId);
            jdbcTemplate.update("DELETE FROM bookings WHERE id = ?", bookingId);
        }
        createdBookingIds.clear();

        for (Long userId : createdUserIds) {
            jdbcTemplate.update("DELETE FROM helper_categories WHERE helper_id = ?", userId);
            jdbcTemplate.update("DELETE FROM helper_profiles WHERE user_id = ?", userId);
            jdbcTemplate.update("DELETE FROM customer_profiles WHERE user_id = ?", userId);
            jdbcTemplate.update("DELETE FROM users WHERE id = ?", userId);
        }
        createdUserIds.clear();

        for (Long catId : createdCategoryIds) {
            jdbcTemplate.update("DELETE FROM categories WHERE id = ?", catId);
        }
        createdCategoryIds.clear();
    }

    private Long createUser(String role) {
        String phone = PaymentTestHelper.nextPhoneNumber();
        Long id = jdbcTemplate.queryForObject(
                "INSERT INTO users (phone, role, status) VALUES (?, CAST(? AS user_role), CAST('ACTIVE' AS user_status)) RETURNING id",
                Long.class, phone, role
        );
        createdUserIds.add(id);
        return id;
    }

    private Long createBooking(Long custId, Long hlpId, String status, BigDecimal hourlyRate, BigDecimal estimateAmount) {
        Long bId = jdbcTemplate.queryForObject("""
            INSERT INTO bookings (
                customer_id, helper_id, category_id, booking_type, status,
                address_text, service_location, estimated_hours, hourly_rate_snapshot,
                minimum_hours_snapshot, commission_percent_snapshot, estimate_amount
            ) VALUES (
                ?, ?, ?, CAST('INSTANT' AS booking_type), CAST(? AS booking_status),
                '123 Hardening St', ST_SetSRID(ST_MakePoint(77.5946, 12.9716), 4326),
                1.5, ?, 1.0, 10.00, ?
            ) RETURNING id
            """, Long.class, custId, hlpId, categoryId, status, hourlyRate, estimateAmount);
        createdBookingIds.add(bId);
        return bId;
    }

    private String createToken(Long userId, List<String> roles, String aud) {
        Instant now = Instant.now();
        JwtClaimsSet claims = JwtClaimsSet.builder()
                .issuer(issuer)
                .audience(List.of(aud))
                .subject(String.valueOf(userId))
                .issuedAt(now)
                .expiresAt(now.plusSeconds(900))
                .claim("token_type", "access")
                .claim("roles", roles)
                .build();
        return jwtEncoder.encode(JwtEncoderParameters.from(JwsHeader.with(MacAlgorithm.HS256).build(), claims)).getTokenValue();
    }

    private String computeHmacHex(byte[] body, String secret) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return HexFormat.of().formatHex(mac.doFinal(body));
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    @Test
    @DisplayName("2B-i. createOrder invokes gateway outside active DB transaction and marks row FAILED via REQUIRES_NEW")
    void createOrderExecutesGatewayOutsideTransactionAndPersistsFailure() {
        Long bookingId = createBooking(customerUserId, helperUserId, "COMPLETED", new BigDecimal("300.00"), new BigDecimal("450.00"));
        AtomicBoolean activeTxDuringGatewayCall = new AtomicBoolean(true);

        PaymentGateway failingGateway = new PaymentGateway() {
            @Override
            public GatewayOrder createOrder(CreateOrderCommand command) {
                activeTxDuringGatewayCall.set(TransactionSynchronizationManager.isActualTransactionActive());
                throw new PaymentGatewayUnavailableException("Simulated gateway timeout");
            }

            @Override
            public boolean verifyWebhookSignature(byte[] rawBody, String signatureHeader) {
                return false;
            }

            @Override
            public ParsedWebhookEvent parseWebhook(byte[] rawBody, Map<String, String> headers) {
                throw new UnsupportedOperationException();
            }

            @Override
            public Optional<GatewayPaymentDetails> fetchPaymentDetails(String gatewayPaymentId) {
                return Optional.empty();
            }

            @Override
            public String providerName() {
                return "mock";
            }

            @Override
            public String publicKeyId() {
                return "pk_test";
            }
        };

        PaymentService isolatedService = new PaymentService(
                jdbcTemplate, billService, failingGateway, paymentProperties, objectMapper, transactionManager
        );

        assertThatThrownBy(() -> isolatedService.createOrder(customerUserId, bookingId))
                .isInstanceOf(PaymentGatewayUnavailableException.class);

        assertThat(activeTxDuringGatewayCall.get()).isFalse();

        Map<String, Object> paymentRow = jdbcTemplate.queryForMap(
                "SELECT status::text AS status, failure_reason FROM payments WHERE booking_id = ?",
                bookingId
        );
        assertThat(paymentRow.get("status")).isEqualTo("FAILED");
        assertThat((String) paymentRow.get("failure_reason")).contains("Simulated gateway timeout");
    }

    @Test
    @DisplayName("2B-ii. RazorpayPaymentGateway enforces readTimeoutMs and throws 503 PaymentGatewayUnavailableException")
    void razorpayGatewayEnforcesReadTimeoutAndMapsTo503() throws Exception {
        HttpServer slowServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        slowServer.createContext("/v1/orders", exchange -> {
            try {
                Thread.sleep(600);
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            }
            byte[] body = "{\"id\":\"order_slow\"}".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, body.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(body);
            }
        });
        slowServer.start();

        try {
            int port = slowServer.getAddress().getPort();
            PaymentProperties slowProps = new PaymentProperties();
            slowProps.getRazorpay().setKeyId("rzp_test_key");
            slowProps.getRazorpay().setKeySecret("rzp_test_secret");
            slowProps.getRazorpay().setBaseUrl("http://127.0.0.1:" + port + "/v1");
            slowProps.getRazorpay().setConnectTimeoutMs(500);
            slowProps.getRazorpay().setReadTimeoutMs(150);

            RazorpayPaymentGateway gateway = new RazorpayPaymentGateway(slowProps, objectMapper, RestClient.builder());

            assertThatThrownBy(() -> gateway.createOrder(new CreateOrderCommand("rcpt_timeout", 45000L, "INR", Map.of())))
                    .isInstanceOf(PaymentGatewayUnavailableException.class)
                    .satisfies(ex -> {
                        ApiException api = (ApiException) ex;
                        assertThat(api.getStatus()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
                        assertThat(api.getCode()).isEqualTo("PAYMENT_GATEWAY_UNAVAILABLE");
                    });
        } finally {
            slowServer.stop(0);
        }
    }

    @Test
    @DisplayName("2B-iii. Zero-amount booking bill returns 0.00 split cleanly and createOrder rejects with 409 BOOKING_NOTHING_TO_PAY")
    void zeroAmountBillReturnsZeroSplitAndCreateOrderRejects409() throws Exception {
        Long bookingId = createBooking(customerUserId, helperUserId, "COMPLETED", BigDecimal.ZERO, BigDecimal.ZERO);
        String customerToken = createToken(customerUserId, List.of("CUSTOMER"), appAudience);

        mockMvc.perform(get("/api/v1/bookings/" + bookingId + "/bill")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + customerToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalAmount").value(0))
                .andExpect(jsonPath("$.split.helperEarning").value(0))
                .andExpect(jsonPath("$.split.commission").value(0))
                .andExpect(jsonPath("$.split.gatewayFee").value(0));

        mockMvc.perform(post("/api/v1/payments/order")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + customerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"bookingId\":" + bookingId + "}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("BOOKING_NOTHING_TO_PAY"));

        Integer paymentCount = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM payments WHERE booking_id = ?", Integer.class, bookingId
        );
        assertThat(paymentCount).isZero();
    }

    @Test
    @DisplayName("2B-iv. Webhook accepts case-insensitive signature and event-id headers")
    void webhookAcceptsLowercaseSignatureAndEventIdHeaders() throws Exception {
        Long bookingId = createBooking(customerUserId, helperUserId, "COMPLETED", new BigDecimal("300.00"), new BigDecimal("450.00"));
        String customerToken = createToken(customerUserId, List.of("CUSTOMER"), appAudience);

        MvcResult orderResult = mockMvc.perform(post("/api/v1/payments/order")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + customerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"bookingId\":" + bookingId + "}"))
                .andExpect(status().isCreated())
                .andReturn();

        String orderId = objectMapper.readTree(orderResult.getResponse().getContentAsString()).get("orderId").asText();
        String eventId = "evt_ci_" + UUID.randomUUID();
        createdWebhookEventIds.add(eventId);

        String webhookJson = """
            {
              "event": "payment.captured",
              "payload": {
                "payment": {
                  "entity": {
                    "id": "pay_test_ci_1",
                    "order_id": "%s",
                    "amount": 45000,
                    "currency": "INR",
                    "status": "captured",
                    "method": "upi"
                  }
                }
              }
            }
            """.formatted(orderId);
        byte[] rawBody = webhookJson.getBytes(StandardCharsets.UTF_8);
        String signature = computeHmacHex(rawBody, paymentProperties.getMock().getWebhookSecret());

        mockMvc.perform(post("/api/v1/payments/webhook")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("x-razorpay-signature", signature)
                        .header("x-razorpay-event-id", eventId)
                        .content(rawBody))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("ok"));
    }

    @Test
    @DisplayName("2B-v. verify validates non-empty request and enforces single-SQL ownership even with mixed IDs")
    void verifyValidatesParamsAndEnforcesOwnership() throws Exception {
        Long otherBookingId = createBooking(otherCustomerUserId, helperUserId, "COMPLETED", new BigDecimal("300.00"), new BigDecimal("450.00"));
        Long ownBookingId = createBooking(customerUserId, helperUserId, "COMPLETED", new BigDecimal("300.00"), new BigDecimal("450.00"));
        String otherToken = createToken(otherCustomerUserId, List.of("CUSTOMER"), appAudience);
        String ownToken = createToken(customerUserId, List.of("CUSTOMER"), appAudience);

        MvcResult otherOrder = mockMvc.perform(post("/api/v1/payments/order")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + otherToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"bookingId\":" + otherBookingId + "}"))
                .andExpect(status().isCreated())
                .andReturn();
        JsonNode otherNode = objectMapper.readTree(otherOrder.getResponse().getContentAsString());
        Long otherPaymentId = otherNode.get("paymentId").asLong();

        MvcResult ownOrder = mockMvc.perform(post("/api/v1/payments/order")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + ownToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"bookingId\":" + ownBookingId + "}"))
                .andExpect(status().isCreated())
                .andReturn();
        String ownOrderId = objectMapper.readTree(ownOrder.getResponse().getContentAsString()).get("orderId").asText();

        // Empty verify params -> 400 VALIDATION_ERROR
        mockMvc.perform(post("/api/v1/payments/verify")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + ownToken))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"));

        // Mixed IDs (other customer's paymentId + own orderId) must NOT leak other customer's payment -> 404
        mockMvc.perform(post("/api/v1/payments/verify")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + ownToken)
                        .param("paymentId", String.valueOf(otherPaymentId))
                        .param("orderId", ownOrderId))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("PAYMENT_NOT_FOUND"));
    }

    @Test
    @DisplayName("2B-vi. GET /api/v1/admin/payments rejects unknown status with 400 INVALID_PARAMETER")
    void adminPaymentsRejectsInvalidStatus() throws Exception {
        String adminToken = createToken(99999L, List.of("ADMIN"), adminAudience);

        mockMvc.perform(get("/api/v1/admin/payments?status=BOGUS")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_PARAMETER"));
    }
}
