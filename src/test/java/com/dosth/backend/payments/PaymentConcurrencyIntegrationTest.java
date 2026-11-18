package com.dosth.backend.payments;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.dosth.backend.config.PaymentProperties;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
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
class PaymentConcurrencyIntegrationTest {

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

    private final List<Long> createdBookingIds = new ArrayList<>();
    private final List<Long> createdUserIds = new ArrayList<>();
    private final List<Long> createdCategoryIds = new ArrayList<>();
    private final List<String> createdWebhookEventIds = new ArrayList<>();

    private Long categoryId;
    private Long customerUserId;
    private Long helperUserId;

    @BeforeEach
    void setUp() {
        String catName = "ConcCat_" + UUID.randomUUID().toString().replace("-", "").substring(0, 10);
        categoryId = jdbcTemplate.queryForObject(
                "INSERT INTO categories (name, description, active) VALUES (?, 'Test', true) RETURNING id",
                Long.class, catName
        );
        createdCategoryIds.add(categoryId);

        customerUserId = createUser("CUSTOMER");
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

    private Long createBooking(Long custId, Long hlpId) {
        Long bId = jdbcTemplate.queryForObject("""
            INSERT INTO bookings (
                customer_id, helper_id, category_id, booking_type, status,
                address_text, service_location, estimated_hours, hourly_rate_snapshot,
                minimum_hours_snapshot, commission_percent_snapshot, estimate_amount
            ) VALUES (
                ?, ?, ?, CAST('INSTANT' AS booking_type), CAST('COMPLETED' AS booking_status),
                '123 Test St', ST_SetSRID(ST_MakePoint(77.5946, 12.9716), 4326),
                1.5, 300.00, 1.0, 10.00, 450.00
            ) RETURNING id
            """, Long.class, custId, hlpId, categoryId);
        createdBookingIds.add(bId);
        return bId;
    }

    private String createToken(Long userId) {
        Instant now = Instant.now();
        JwtClaimsSet claims = JwtClaimsSet.builder()
                .issuer(issuer)
                .audience(List.of(appAudience))
                .subject(String.valueOf(userId))
                .issuedAt(now)
                .expiresAt(now.plusSeconds(900))
                .claim("token_type", "access")
                .claim("roles", List.of("CUSTOMER"))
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
    @DisplayName("Concurrent duplicate webhook deliveries (8 threads) produce exactly one SUCCESS and one set of ledger rows")
    void testConcurrentWebhookDeliveries() throws Exception {
        Long bookingId = createBooking(customerUserId, helperUserId);
        String token = createToken(customerUserId);

        MvcResult orderResult = mockMvc.perform(post("/api/v1/payments/order")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"bookingId\":" + bookingId + "}"))
                .andExpect(status().isCreated())
                .andReturn();

        String orderId = objectMapper.readTree(orderResult.getResponse().getContentAsString()).get("orderId").asText();

        String webhookJson = """
            {
              "event": "payment.captured",
              "payload": {
                "payment": {
                  "entity": {
                    "id": "pay_conc_001",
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
        String eventId = "evt_conc_" + UUID.randomUUID();
        createdWebhookEventIds.add(eventId);

        int threadCount = 8;
        ExecutorService executor = Executors.newFixedThreadPool(threadCount);
        List<Callable<Integer>> tasks = new ArrayList<>();

        for (int i = 0; i < threadCount; i++) {
            tasks.add(() -> {
                MvcResult res = mockMvc.perform(post("/api/v1/payments/webhook")
                                .contentType(MediaType.APPLICATION_JSON)
                                .header("X-Razorpay-Signature", signature)
                                .header("X-Razorpay-Event-Id", eventId)
                                .content(rawBody))
                        .andReturn();
                return res.getResponse().getStatus();
            });
        }

        List<Future<Integer>> futures = executor.invokeAll(tasks);
        executor.shutdown();

        for (Future<Integer> f : futures) {
            assertThat(f.get()).isEqualTo(200);
        }

        // Verify exactly one payment in SUCCESS
        Integer successPayments = jdbcTemplate.queryForObject(
                "SELECT count(*) FROM payments WHERE booking_id = ? AND status = CAST('SUCCESS' AS payment_status)",
                Integer.class, bookingId
        );
        assertThat(successPayments).isEqualTo(1);

        // Verify booking is PAID
        String bookingStatus = jdbcTemplate.queryForObject(
                "SELECT status::text FROM bookings WHERE id = ?",
                String.class, bookingId
        );
        assertThat(bookingStatus).isEqualTo("PAID");

        // Verify exactly 5 ledger entries
        Integer ledgerCount = jdbcTemplate.queryForObject(
                "SELECT count(*) FROM ledger_entries WHERE booking_id = ?",
                Integer.class, bookingId
        );
        assertThat(ledgerCount).isEqualTo(5);
    }
}
