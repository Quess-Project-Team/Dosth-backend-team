package com.dosth.backend.payments;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.dosth.backend.config.PaymentProperties;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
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
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

@SpringBootTest
@AutoConfigureMockMvc
class PaymentIntegrationTest {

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
        String catName = "TestCat_" + UUID.randomUUID().toString().replace("-", "").substring(0, 10);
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

    private Long createBooking(Long custId, Long hlpId, String status) {
        Long bId = jdbcTemplate.queryForObject("""
            INSERT INTO bookings (
                customer_id, helper_id, category_id, booking_type, status,
                address_text, service_location, estimated_hours, hourly_rate_snapshot,
                minimum_hours_snapshot, commission_percent_snapshot, estimate_amount
            ) VALUES (
                ?, ?, ?, CAST('INSTANT' AS booking_type), CAST(? AS booking_status),
                '123 Test St', ST_SetSRID(ST_MakePoint(77.5946, 12.9716), 4326),
                1.5, 300.00, 1.0, 10.00, 450.00
            ) RETURNING id
            """, Long.class, custId, hlpId, categoryId, status);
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
    @DisplayName("1. createOrder happy path returns 201 with gateway order id and amount")
    void testCreateOrderHappyPath() throws Exception {
        Long bookingId = createBooking(customerUserId, helperUserId, "COMPLETED");
        String token = createToken(customerUserId, List.of("CUSTOMER"), appAudience);

        mockMvc.perform(post("/api/v1/payments/order")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"bookingId\":" + bookingId + "}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.bookingId").value(bookingId))
                .andExpect(jsonPath("$.orderId").isNotEmpty())
                .andExpect(jsonPath("$.amount").value(450.00))
                .andExpect(jsonPath("$.amountPaise").value(45000))
                .andExpect(jsonPath("$.currency").value("INR"))
                .andExpect(jsonPath("$.status").value("CREATED"));
    }

    @Test
    @DisplayName("2. createOrder returns 404 when customer is not the booking owner")
    void testCreateOrderNotOwnerReturns404() throws Exception {
        Long bookingId = createBooking(customerUserId, helperUserId, "COMPLETED");
        String otherToken = createToken(otherCustomerUserId, List.of("CUSTOMER"), appAudience);

        mockMvc.perform(post("/api/v1/payments/order")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + otherToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"bookingId\":" + bookingId + "}"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("BOOKING_NOT_FOUND"));
    }

    @Test
    @DisplayName("3. createOrder returns 409 when booking is not in COMPLETED status")
    void testCreateOrderNotCompletedReturns409() throws Exception {
        Long bookingId = createBooking(customerUserId, helperUserId, "STARTED");
        String token = createToken(customerUserId, List.of("CUSTOMER"), appAudience);

        mockMvc.perform(post("/api/v1/payments/order")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"bookingId\":" + bookingId + "}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("BOOKING_NOT_PAYABLE"));
    }

    @Test
    @DisplayName("4. Second createOrder call returns the same open gateway order (idempotent)")
    void testCreateOrderIdempotency() throws Exception {
        Long bookingId = createBooking(customerUserId, helperUserId, "COMPLETED");
        String token = createToken(customerUserId, List.of("CUSTOMER"), appAudience);

        MvcResult first = mockMvc.perform(post("/api/v1/payments/order")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"bookingId\":" + bookingId + "}"))
                .andExpect(status().isCreated())
                .andReturn();

        JsonNode firstNode = objectMapper.readTree(first.getResponse().getContentAsString());
        String orderId1 = firstNode.get("orderId").asText();

        MvcResult second = mockMvc.perform(post("/api/v1/payments/order")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"bookingId\":" + bookingId + "}"))
                .andExpect(status().isCreated())
                .andReturn();

        JsonNode secondNode = objectMapper.readTree(second.getResponse().getContentAsString());
        String orderId2 = secondNode.get("orderId").asText();

        assertThat(orderId1).isEqualTo(orderId2);
    }

    @Test
    @DisplayName("5. Client-supplied amount field is ignored and server bill is used")
    void testClientSuppliedAmountIsIgnored() throws Exception {
        Long bookingId = createBooking(customerUserId, helperUserId, "COMPLETED");
        String token = createToken(customerUserId, List.of("CUSTOMER"), appAudience);

        // Unknown property (amount: 1.00) must be ignored, server-calculated bill (450.00) used
        MvcResult result = mockMvc.perform(post("/api/v1/payments/order")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"bookingId\":" + bookingId + ", \"amount\": 1.00}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.amount").value(450.00))
                .andExpect(jsonPath("$.amountPaise").value(45000))
                .andReturn();

        JsonNode responseNode = objectMapper.readTree(result.getResponse().getContentAsString());
        Long paymentId = responseNode.get("paymentId").asLong();

        // Verify database row amount is 450.00, never the client value 1.00
        BigDecimal dbAmount = jdbcTemplate.queryForObject(
                "SELECT amount FROM payments WHERE id = ?", BigDecimal.class, paymentId
        );
        assertThat(dbAmount).isEqualByComparingTo(new BigDecimal("450.00"));
    }

    @Test
    @DisplayName("6. Webhook success -> payment SUCCESS + booking PAID + 5 ledger rows summing to total")
    void testWebhookSuccessFlow() throws Exception {
        Long bookingId = createBooking(customerUserId, helperUserId, "COMPLETED");
        String token = createToken(customerUserId, List.of("CUSTOMER"), appAudience);

        MvcResult orderResult = mockMvc.perform(post("/api/v1/payments/order")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"bookingId\":" + bookingId + "}"))
                .andExpect(status().isCreated())
                .andReturn();

        String orderId = objectMapper.readTree(orderResult.getResponse().getContentAsString()).get("orderId").asText();
        String eventId = "evt_test_" + UUID.randomUUID();
        createdWebhookEventIds.add(eventId);

        String webhookJson = """
            {
              "event": "payment.captured",
              "payload": {
                "payment": {
                  "entity": {
                    "id": "pay_test_001",
                    "order_id": "%s",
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
            """.formatted(orderId);

        byte[] rawBody = webhookJson.getBytes(StandardCharsets.UTF_8);
        String secret = paymentProperties.getMock().getWebhookSecret();
        String signature = computeHmacHex(rawBody, secret);

        mockMvc.perform(post("/api/v1/payments/webhook")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("X-Razorpay-Signature", signature)
                        .header("X-Razorpay-Event-Id", eventId)
                        .content(rawBody))
                .andExpect(status().isOk());

        // Verify payment is SUCCESS
        String paymentStatus = jdbcTemplate.queryForObject(
                "SELECT status::text FROM payments WHERE gateway_order_id = ?",
                String.class, orderId
        );
        assertThat(paymentStatus).isEqualTo("SUCCESS");

        // Verify booking is PAID
        String bookingStatus = jdbcTemplate.queryForObject(
                "SELECT status::text FROM bookings WHERE id = ?",
                String.class, bookingId
        );
        assertThat(bookingStatus).isEqualTo("PAID");

        // Verify ledger entries count = 5
        Integer ledgerCount = jdbcTemplate.queryForObject(
                "SELECT count(*) FROM ledger_entries WHERE booking_id = ?",
                Integer.class, bookingId
        );
        assertThat(ledgerCount).isEqualTo(5);

        // Verify ledger entries sum equals 450.00
        BigDecimal helperEarning = jdbcTemplate.queryForObject(
                "SELECT amount FROM ledger_entries WHERE booking_id = ? AND entry_type = 'HELPER_EARNING'",
                BigDecimal.class, bookingId
        );
        BigDecimal commission = jdbcTemplate.queryForObject(
                "SELECT amount FROM ledger_entries WHERE booking_id = ? AND entry_type = 'PLATFORM_COMMISSION'",
                BigDecimal.class, bookingId
        );
        BigDecimal fee = jdbcTemplate.queryForObject(
                "SELECT amount FROM ledger_entries WHERE booking_id = ? AND entry_type = 'GATEWAY_FEE'",
                BigDecimal.class, bookingId
        );
        BigDecimal tax = jdbcTemplate.queryForObject(
                "SELECT amount FROM ledger_entries WHERE booking_id = ? AND entry_type = 'GATEWAY_FEE_TAX'",
                BigDecimal.class, bookingId
        );
        BigDecimal customerPayment = jdbcTemplate.queryForObject(
                "SELECT amount FROM ledger_entries WHERE booking_id = ? AND entry_type = 'CUSTOMER_PAYMENT'",
                BigDecimal.class, bookingId
        );

        assertThat(customerPayment).isEqualByComparingTo("450.00");
        assertThat(commission).isEqualByComparingTo("45.00");
        assertThat(fee).isEqualByComparingTo("9.00");
        assertThat(tax).isEqualByComparingTo("1.62");
        assertThat(helperEarning).isEqualByComparingTo("394.38");

        BigDecimal sum = commission.add(fee).add(tax).add(helperEarning);
        assertThat(sum).isEqualByComparingTo(customerPayment);

        // Helper row has helper's user_id
        Long helperUserInLedger = jdbcTemplate.queryForObject(
                "SELECT user_id FROM ledger_entries WHERE booking_id = ? AND entry_type = 'HELPER_EARNING'",
                Long.class, bookingId
        );
        assertThat(helperUserInLedger).isEqualTo(helperUserId);
    }

    @Test
    @DisplayName("7. Duplicate webhook event returns 200 and does not insert duplicate ledger rows")
    void testDuplicateWebhookEventIdempotency() throws Exception {
        Long bookingId = createBooking(customerUserId, helperUserId, "COMPLETED");
        String token = createToken(customerUserId, List.of("CUSTOMER"), appAudience);

        MvcResult orderResult = mockMvc.perform(post("/api/v1/payments/order")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"bookingId\":" + bookingId + "}"))
                .andExpect(status().isCreated())
                .andReturn();

        String orderId = objectMapper.readTree(orderResult.getResponse().getContentAsString()).get("orderId").asText();
        String eventId = "evt_dup_" + UUID.randomUUID();
        createdWebhookEventIds.add(eventId);

        String webhookJson = """
            {
              "event": "payment.captured",
              "payload": {
                "payment": {
                  "entity": {
                    "id": "pay_test_dup",
                    "order_id": "%s",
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
            """.formatted(orderId);

        byte[] rawBody = webhookJson.getBytes(StandardCharsets.UTF_8);
        String secret = paymentProperties.getMock().getWebhookSecret();
        String signature = computeHmacHex(rawBody, secret);

        // First delivery
        mockMvc.perform(post("/api/v1/payments/webhook")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("X-Razorpay-Signature", signature)
                        .header("X-Razorpay-Event-Id", eventId)
                        .content(rawBody))
                .andExpect(status().isOk());

        // Second delivery (duplicate event)
        mockMvc.perform(post("/api/v1/payments/webhook")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("X-Razorpay-Signature", signature)
                        .header("X-Razorpay-Event-Id", eventId)
                        .content(rawBody))
                .andExpect(status().isOk());

        Integer ledgerCount = jdbcTemplate.queryForObject(
                "SELECT count(*) FROM ledger_entries WHERE booking_id = ?",
                Integer.class, bookingId
        );
        assertThat(ledgerCount).isEqualTo(5);
    }

    @Test
    @DisplayName("8. Invalid webhook signature returns 400 and stores nothing")
    void testInvalidWebhookSignatureRejected() throws Exception {
        String eventId = "evt_bad_sig_" + UUID.randomUUID();
        createdWebhookEventIds.add(eventId);

        String webhookJson = "{\"event\": \"payment.captured\"}";
        byte[] rawBody = webhookJson.getBytes(StandardCharsets.UTF_8);

        mockMvc.perform(post("/api/v1/payments/webhook")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("X-Razorpay-Signature", "bad_signature_hex")
                        .header("X-Razorpay-Event-Id", eventId)
                        .content(rawBody))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("WEBHOOK_SIGNATURE_INVALID"));

        Integer storedCount = jdbcTemplate.queryForObject(
                "SELECT count(*) FROM payment_webhook_events WHERE event_id = ?",
                Integer.class, eventId
        );
        assertThat(storedCount).isZero();
    }

    @Test
    @DisplayName("9. Amount mismatch in webhook returns 200, marks event FAILED, does NOT mark booking PAID")
    void testAmountMismatchDoesNotMarkPaid() throws Exception {
        Long bookingId = createBooking(customerUserId, helperUserId, "COMPLETED");
        String token = createToken(customerUserId, List.of("CUSTOMER"), appAudience);

        MvcResult orderResult = mockMvc.perform(post("/api/v1/payments/order")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"bookingId\":" + bookingId + "}"))
                .andExpect(status().isCreated())
                .andReturn();

        String orderId = objectMapper.readTree(orderResult.getResponse().getContentAsString()).get("orderId").asText();
        String eventId = "evt_mismatch_" + UUID.randomUUID();
        createdWebhookEventIds.add(eventId);

        String webhookJson = """
            {
              "event": "payment.captured",
              "payload": {
                "payment": {
                  "entity": {
                    "id": "pay_test_mismatch",
                    "order_id": "%s",
                    "amount": 99999,
                    "currency": "INR",
                    "status": "captured",
                    "method": "upi"
                  }
                }
              }
            }
            """.formatted(orderId);

        byte[] rawBody = webhookJson.getBytes(StandardCharsets.UTF_8);
        String secret = paymentProperties.getMock().getWebhookSecret();
        String signature = computeHmacHex(rawBody, secret);

        mockMvc.perform(post("/api/v1/payments/webhook")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("X-Razorpay-Signature", signature)
                        .header("X-Razorpay-Event-Id", eventId)
                        .content(rawBody))
                .andExpect(status().isOk());

        String bookingStatus = jdbcTemplate.queryForObject(
                "SELECT status::text FROM bookings WHERE id = ?",
                String.class, bookingId
        );
        assertThat(bookingStatus).isEqualTo("COMPLETED");

        String eventStatus = jdbcTemplate.queryForObject(
                "SELECT status FROM payment_webhook_events WHERE event_id = ?",
                String.class, eventId
        );
        assertThat(eventStatus).isEqualTo("FAILED");
    }

    @Test
    @DisplayName("10. payment.failed marks payment FAILED, booking stays COMPLETED for retry")
    void testPaymentFailedFlow() throws Exception {
        Long bookingId = createBooking(customerUserId, helperUserId, "COMPLETED");
        String token = createToken(customerUserId, List.of("CUSTOMER"), appAudience);

        MvcResult orderResult = mockMvc.perform(post("/api/v1/payments/order")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"bookingId\":" + bookingId + "}"))
                .andExpect(status().isCreated())
                .andReturn();

        String orderId = objectMapper.readTree(orderResult.getResponse().getContentAsString()).get("orderId").asText();
        String eventId = "evt_fail_" + UUID.randomUUID();
        createdWebhookEventIds.add(eventId);

        String webhookJson = """
            {
              "event": "payment.failed",
              "payload": {
                "payment": {
                  "entity": {
                    "id": "pay_test_failed",
                    "order_id": "%s",
                    "amount": 45000,
                    "currency": "INR",
                    "status": "failed",
                    "error_description": "Card expired"
                  }
                }
              }
            }
            """.formatted(orderId);

        byte[] rawBody = webhookJson.getBytes(StandardCharsets.UTF_8);
        String secret = paymentProperties.getMock().getWebhookSecret();
        String signature = computeHmacHex(rawBody, secret);

        mockMvc.perform(post("/api/v1/payments/webhook")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("X-Razorpay-Signature", signature)
                        .header("X-Razorpay-Event-Id", eventId)
                        .content(rawBody))
                .andExpect(status().isOk());

        String paymentStatus = jdbcTemplate.queryForObject(
                "SELECT status::text FROM payments WHERE gateway_order_id = ?",
                String.class, orderId
        );
        assertThat(paymentStatus).isEqualTo("FAILED");

        String bookingStatus = jdbcTemplate.queryForObject(
                "SELECT status::text FROM bookings WHERE id = ?",
                String.class, bookingId
        );
        assertThat(bookingStatus).isEqualTo("COMPLETED");

        // Customer can retry creating order
        mockMvc.perform(post("/api/v1/payments/order")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"bookingId\":" + bookingId + "}"))
                .andExpect(status().isCreated());
    }

    @Test
    @DisplayName("11. /verify is read-only and returns current payment status")
    void testVerifyEndpointIsReadOnly() throws Exception {
        Long bookingId = createBooking(customerUserId, helperUserId, "COMPLETED");
        String token = createToken(customerUserId, List.of("CUSTOMER"), appAudience);

        MvcResult orderResult = mockMvc.perform(post("/api/v1/payments/order")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"bookingId\":" + bookingId + "}"))
                .andExpect(status().isCreated())
                .andReturn();

        JsonNode orderNode = objectMapper.readTree(orderResult.getResponse().getContentAsString());
        Long paymentId = orderNode.get("paymentId").asLong();
        String orderId = orderNode.get("orderId").asText();

        mockMvc.perform(post("/api/v1/payments/verify?paymentId=" + paymentId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.paymentId").value(paymentId))
                .andExpect(jsonPath("$.gatewayOrderId").value(orderId))
                .andExpect(jsonPath("$.status").value("CREATED"))
                .andExpect(jsonPath("$.bookingStatus").value("COMPLETED"));
    }

    @Test
    @DisplayName("12. Role access rules: helper cannot create order, customer cannot access admin payments, unauthenticated returns 401")
    void testRoleAccessRules() throws Exception {
        Long bookingId = createBooking(customerUserId, helperUserId, "COMPLETED");
        String helperToken = createToken(helperUserId, List.of("HELPER"), appAudience);
        String customerToken = createToken(customerUserId, List.of("CUSTOMER"), appAudience);
        String adminToken = createToken(99999L, List.of("ADMIN"), adminAudience);

        // Helper cannot call /api/v1/payments/order
        mockMvc.perform(post("/api/v1/payments/order")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + helperToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"bookingId\":" + bookingId + "}"))
                .andExpect(status().isForbidden());

        // Customer cannot call /api/v1/admin/payments
        mockMvc.perform(get("/api/v1/admin/payments")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + customerToken))
                .andExpect(status().isForbidden());

        // Unauthenticated access returns 401
        mockMvc.perform(get("/api/v1/admin/payments"))
                .andExpect(status().isUnauthorized());

        // Admin can call /api/v1/admin/payments
        mockMvc.perform(get("/api/v1/admin/payments?size=200")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.size").value(100)); // Capped at 100
    }

    @Test
    @DisplayName("13. Helper earnings only returns own rows")
    void testHelperEarningsIsolation() throws Exception {
        Long bookingId = createBooking(customerUserId, helperUserId, "COMPLETED");
        String custToken = createToken(customerUserId, List.of("CUSTOMER"), appAudience);
        String helperToken = createToken(helperUserId, List.of("HELPER"), appAudience);

        MvcResult orderResult = mockMvc.perform(post("/api/v1/payments/order")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + custToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"bookingId\":" + bookingId + "}"))
                .andExpect(status().isCreated())
                .andReturn();

        String orderId = objectMapper.readTree(orderResult.getResponse().getContentAsString()).get("orderId").asText();
        String eventId = "evt_earn_" + UUID.randomUUID();
        createdWebhookEventIds.add(eventId);

        String webhookJson = """
            {
              "event": "payment.captured",
              "payload": {
                "payment": {
                  "entity": {
                    "id": "pay_test_earn",
                    "order_id": "%s",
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
            """.formatted(orderId);

        byte[] rawBody = webhookJson.getBytes(StandardCharsets.UTF_8);
        String secret = paymentProperties.getMock().getWebhookSecret();
        String signature = computeHmacHex(rawBody, secret);

        mockMvc.perform(post("/api/v1/payments/webhook")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("X-Razorpay-Signature", signature)
                        .header("X-Razorpay-Event-Id", eventId)
                        .content(rawBody))
                .andExpect(status().isOk());

        mockMvc.perform(get("/api/v1/helpers/me/earnings")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + helperToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalEarned").value(394.38))
                .andExpect(jsonPath("$.totalJobs").value(1))
                .andExpect(jsonPath("$.entries[0].amount").value(394.38));
    }
}
