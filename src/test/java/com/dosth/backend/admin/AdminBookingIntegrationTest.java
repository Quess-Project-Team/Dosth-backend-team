package com.dosth.backend.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.not;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpHeaders;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

@SpringBootTest
@AutoConfigureMockMvc
class AdminBookingIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JwtEncoder jwtEncoder;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private ObjectMapper objectMapper;

    @Value("${jwt.issuer:dosth-backend}")
    private String issuer;

    @Value("${jwt.audience:dosth-admin}")
    private String adminAudience;

    @Value("${jwt.app-audience:dosth-app}")
    private String appAudience;

    private final List<Long> createdBookingEventIds = new ArrayList<>();
    private final List<Long> createdRatingIds = new ArrayList<>();
    private final List<Long> createdLedgerEntryIds = new ArrayList<>();
    private final List<Long> createdPaymentIds = new ArrayList<>();
    private final List<Long> createdDisputeIds = new ArrayList<>();
    private final List<Long> createdBillingRecordIds = new ArrayList<>();
    private final List<Long> createdJobSessionIds = new ArrayList<>();
    private final List<Long> createdBookingIds = new ArrayList<>();
    private final List<Long> createdCategoryIds = new ArrayList<>();
    private final List<Long> createdUserIds = new ArrayList<>();

    private Long activeAdminId;
    private String activeAdminToken;

    @BeforeEach
    void setUp() {
        String adminUsername = AdminTestSupport.nextUsername();
        activeAdminId = AdminTestSupport.createAdminUser(jdbcTemplate, adminUsername, "ACTIVE");
        createdUserIds.add(activeAdminId);

        activeAdminToken = AdminTestSupport.generateToken(jwtEncoder, issuer, adminAudience, activeAdminId, "ADMIN");
    }

    @AfterEach
    void tearDown() {
        for (Long id : createdBookingEventIds) {
            jdbcTemplate.update("DELETE FROM booking_events WHERE id = ?", id);
        }
        createdBookingEventIds.clear();

        for (Long id : createdRatingIds) {
            jdbcTemplate.update("DELETE FROM ratings WHERE id = ?", id);
        }
        createdRatingIds.clear();

        for (Long id : createdLedgerEntryIds) {
            jdbcTemplate.update("DELETE FROM ledger_entries WHERE id = ?", id);
        }
        createdLedgerEntryIds.clear();

        for (Long id : createdPaymentIds) {
            jdbcTemplate.update("DELETE FROM payments WHERE id = ?", id);
        }
        createdPaymentIds.clear();

        for (Long id : createdDisputeIds) {
            jdbcTemplate.update("DELETE FROM disputes WHERE id = ?", id);
        }
        createdDisputeIds.clear();

        for (Long id : createdBillingRecordIds) {
            jdbcTemplate.update("DELETE FROM billing_records WHERE id = ?", id);
        }
        createdBillingRecordIds.clear();

        for (Long id : createdJobSessionIds) {
            jdbcTemplate.update("DELETE FROM job_sessions WHERE id = ?", id);
        }
        createdJobSessionIds.clear();

        for (Long id : createdBookingIds) {
            jdbcTemplate.update("DELETE FROM bookings WHERE id = ?", id);
        }
        createdBookingIds.clear();

        for (Long id : createdCategoryIds) {
            jdbcTemplate.update("DELETE FROM categories WHERE id = ?", id);
        }
        createdCategoryIds.clear();

        for (Long uid : createdUserIds) {
            jdbcTemplate.update("DELETE FROM helper_profiles WHERE user_id = ?", uid);
            jdbcTemplate.update("DELETE FROM customer_profiles WHERE user_id = ?", uid);
            jdbcTemplate.update("DELETE FROM admin_credentials WHERE user_id = ?", uid);
            jdbcTemplate.update("DELETE FROM user_credentials WHERE user_id = ?", uid);
            jdbcTemplate.update("DELETE FROM users WHERE id = ?", uid);
        }
        createdUserIds.clear();
    }

    @Test
    @DisplayName("API086 - Security Matrix: 401 unauthenticated, 403 customer, 403 helper, 200 admin")
    void securityMatrix_bookingsList() throws Exception {
        mockMvc.perform(get("/api/v1/admin/bookings"))
                .andExpect(status().isUnauthorized());

        String custToken = AdminTestSupport.generateToken(jwtEncoder, issuer, appAudience, 9991L, "CUSTOMER");
        mockMvc.perform(get("/api/v1/admin/bookings")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + custToken))
                .andExpect(status().isForbidden());

        String helperToken = AdminTestSupport.generateToken(jwtEncoder, issuer, appAudience, 9992L, "HELPER");
        mockMvc.perform(get("/api/v1/admin/bookings")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + helperToken))
                .andExpect(status().isForbidden());

        mockMvc.perform(get("/api/v1/admin/bookings")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + activeAdminToken))
                .andExpect(status().isOk());
    }

    @Test
    @DisplayName("API086 - Validation rules: invalid status, invalid date range, unknown sort, pagination limits")
    void validationRules_bookingsList() throws Exception {
        // Invalid status
        mockMvc.perform(get("/api/v1/admin/bookings")
                        .param("status", "INVALID_STATUS")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + activeAdminToken))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_PARAMETER"));

        // createdFrom > createdTo
        mockMvc.perform(get("/api/v1/admin/bookings")
                        .param("createdFrom", "2026-05-10")
                        .param("createdTo", "2026-05-01")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + activeAdminToken))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_PARAMETER"));

        // Date range > 366 days
        mockMvc.perform(get("/api/v1/admin/bookings")
                        .param("createdFrom", "2024-01-01")
                        .param("createdTo", "2025-01-05")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + activeAdminToken))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_PARAMETER"));

        // Invalid sortBy
        mockMvc.perform(get("/api/v1/admin/bookings")
                        .param("sortBy", "sqlInjectionAttempt")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + activeAdminToken))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_PARAMETER"));

        // Size > 100
        mockMvc.perform(get("/api/v1/admin/bookings")
                        .param("size", "101")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + activeAdminToken))
                .andExpect(status().isBadRequest());
    }

    @Test
    @DisplayName("API086 - List search, filters, repeatable status, and PRIVACY guarantee (no coordinates/phones/address/otp in list)")
    void listSearchAndPrivacyGuarantee() throws Exception {
        String catName = AdminTestSupport.nextCategoryName();
        Long catId = jdbcTemplate.queryForObject(
                "INSERT INTO categories (name, description, active) VALUES (?, 'Desc', true) RETURNING id",
                Long.class, catName
        );
        createdCategoryIds.add(catId);

        Long custId = AdminTestSupport.createCustomerUser(jdbcTemplate, "ACTIVE");
        createdUserIds.add(custId);
        jdbcTemplate.update("INSERT INTO customer_profiles (user_id, full_name, email) VALUES (?, 'Anita Rao', 'anita@example.com')", custId);

        Long helperId = AdminTestSupport.createHelperUser(jdbcTemplate, "APPROVED");
        createdUserIds.add(helperId);

        Long bookingId = jdbcTemplate.queryForObject("""
                INSERT INTO bookings (
                    customer_id, helper_id, category_id, booking_type, status,
                    address_text, service_location, estimated_hours, hourly_rate_snapshot,
                    minimum_hours_snapshot, commission_percent_snapshot, estimate_amount,
                    created_at, updated_at
                ) VALUES (
                    ?, ?, ?, CAST('INSTANT' AS booking_type), CAST('COMPLETED' AS booking_status),
                    'Confidential Secret Street 123', ST_SetSRID(ST_MakePoint(77.5946, 12.9716), 4326),
                    2.0, 300.00, 1.0, 15.00, 600.00, NOW(), NOW()
                ) RETURNING id
                """, Long.class, custId, helperId, catId);
        createdBookingIds.add(bookingId);

        Long billingId = jdbcTemplate.queryForObject("""
                INSERT INTO billing_records (
                    booking_id, actual_minutes, billable_minutes, hourly_rate_snapshot,
                    minimum_hours_snapshot, subtotal_amount, commission_percent_snapshot,
                    commission_amount, total_amount, calculated_at
                ) VALUES (
                    ?, 120, 120, 300.00, 1.0, 600.00, 15.00, 90.00, 600.00, NOW()
                ) RETURNING id
                """, Long.class, bookingId);
        createdBillingRecordIds.add(billingId);

        // Filter by repeatable status
        MvcResult result = mockMvc.perform(get("/api/v1/admin/bookings")
                        .param("status", "COMPLETED", "PAID")
                        .param("q", "Anita")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + activeAdminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content[0].id").value(bookingId))
                .andExpect(jsonPath("$.content[0].customer.fullName").value("Anita Rao"))
                .andExpect(jsonPath("$.content[0].category.name").value(catName))
                .andExpect(jsonPath("$.content[0].estimateAmount").value(600.00))
                .andExpect(jsonPath("$.content[0].finalAmount").value(600.00))
                .andExpect(jsonPath("$.content[0].hasOpenDispute").value(false))
                .andReturn();

        // PRIVACY ASSERTIONS: list item must NOT contain phone, coordinates, addressText or OTP
        String body = result.getResponse().getContentAsString();
        JsonNode root = objectMapper.readTree(body);
        JsonNode firstItem = root.path("content").get(0);

        assertThat(firstItem.has("phone")).isFalse();
        assertThat(firstItem.has("addressText")).isFalse();
        assertThat(firstItem.has("serviceLocation")).isFalse();
        assertThat(firstItem.has("coordinates")).isFalse();
        assertThat(firstItem.has("otp")).isFalse();
        assertThat(firstItem.has("startOtpHash")).isFalse();
        assertThat(body).doesNotContain("Confidential Secret Street");
    }

    @Test
    @DisplayName("API087 - Booking lifecycle detail: masked phone, redacted timeline, job session without OTP hash, 404 on unknown")
    void bookingDetailLifecycle() throws Exception {
        // Unknown booking -> 404
        mockMvc.perform(get("/api/v1/admin/bookings/99999999")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + activeAdminToken))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("BOOKING_NOT_FOUND"));

        String catName = AdminTestSupport.nextCategoryName();
        Long catId = jdbcTemplate.queryForObject(
                "INSERT INTO categories (name, description, active) VALUES (?, 'Desc', true) RETURNING id",
                Long.class, catName
        );
        createdCategoryIds.add(catId);

        Long custId = AdminTestSupport.createCustomerUser(jdbcTemplate, "ACTIVE");
        createdUserIds.add(custId);
        jdbcTemplate.update("INSERT INTO customer_profiles (user_id, full_name, email) VALUES (?, 'Anita Rao', 'anita@example.com')", custId);

        Long helperId = AdminTestSupport.createHelperUser(jdbcTemplate, "APPROVED");
        createdUserIds.add(helperId);

        OffsetDateTime now = OffsetDateTime.now();
        Long bookingId = jdbcTemplate.queryForObject("""
                INSERT INTO bookings (
                    customer_id, helper_id, category_id, booking_type, status,
                    address_text, service_location, estimated_hours, hourly_rate_snapshot,
                    minimum_hours_snapshot, commission_percent_snapshot, estimate_amount,
                    assigned_at, created_at, updated_at
                ) VALUES (
                    ?, ?, ?, CAST('INSTANT' AS booking_type), CAST('COMPLETED' AS booking_status),
                    '123 Palm Ave', ST_SetSRID(ST_MakePoint(77.5946, 12.9716), 4326),
                    2.0, 300.00, 1.0, 15.00, 600.00,
                    ?, ?, ?
                ) RETURNING id
                """, Long.class, custId, helperId, catId, now, now, now);
        createdBookingIds.add(bookingId);

        // Job session
        Long sessionId = jdbcTemplate.queryForObject("""
                INSERT INTO job_sessions (
                    booking_id, start_otp_hash, started_at, ended_at, otp_verified_at
                ) VALUES (
                    ?, 'super_secret_otp_hash_never_leak', ?, ?, ?
                ) RETURNING id
                """, Long.class, bookingId, now, now.plusMinutes(90), now);
        createdJobSessionIds.add(sessionId);

        // Timeline event with sensitive key
        Long eventId = jdbcTemplate.queryForObject("""
                INSERT INTO booking_events (
                    booking_id, event_type, actor_user_id, payload, occurred_at
                ) VALUES (
                    ?, 'JOB_STARTED', ?, CAST('{"otp": "123456", "note": "safeNote"}' AS jsonb), ?
                ) RETURNING id
                """, Long.class, bookingId, helperId, now);
        createdBookingEventIds.add(eventId);

        // Payment
        Long paymentId = jdbcTemplate.queryForObject("""
                INSERT INTO payments (
                    booking_id, gateway, gateway_order_id, gateway_payment_id,
                    amount, currency, status, fee_amount, fee_tax_amount, paid_at, created_at, updated_at
                ) VALUES (
                    ?, 'RAZORPAY', 'order_det_1', 'pay_det_1',
                    600.00, 'INR', CAST('SUCCESS' AS payment_status), 12.00, 2.16, ?, ?, ?
                ) RETURNING id
                """, Long.class, bookingId, now, now, now);
        createdPaymentIds.add(paymentId);

        // Detail call
        MvcResult result = mockMvc.perform(get("/api/v1/admin/bookings/" + bookingId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + activeAdminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.booking.id").value(bookingId))
                .andExpect(jsonPath("$.customer.fullName").value("Anita Rao"))
                .andExpect(jsonPath("$.customer.maskedPhone").value(containsString("******")))
                .andExpect(jsonPath("$.helper.maskedPhone").value(containsString("******")))
                .andExpect(jsonPath("$.helper.approvalStatus").value("APPROVED"))
                .andExpect(jsonPath("$.jobSession.otpVerified").value(true))
                .andExpect(jsonPath("$.jobSession.durationMinutes").value(90))
                .andExpect(jsonPath("$.payments[0].amount").value(600.00))
                .andExpect(jsonPath("$.timeline[0].eventType").value("JOB_STARTED"))
                .andExpect(jsonPath("$.timeline[0].payload.otp").value("***"))
                .andExpect(jsonPath("$.timeline[0].payload.note").value("safeNote"))
                .andReturn();

        // Ensure NO OTP hash or coordinates leak anywhere in JSON
        String body = result.getResponse().getContentAsString();
        assertThat(body).doesNotContain("super_secret_otp_hash_never_leak");
        assertThat(body).doesNotContain("startOtpHash");
        assertThat(body).doesNotContain("serviceLocation");
    }
}
