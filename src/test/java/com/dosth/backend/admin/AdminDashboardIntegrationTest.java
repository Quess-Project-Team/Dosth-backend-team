package com.dosth.backend.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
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
class AdminDashboardIntegrationTest {

    private static final ZoneId KOLKATA_ZONE = ZoneId.of("Asia/Kolkata");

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

    private final List<Long> createdLedgerEntryIds = new ArrayList<>();
    private final List<Long> createdPaymentIds = new ArrayList<>();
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
        for (Long id : createdLedgerEntryIds) {
            jdbcTemplate.update("DELETE FROM ledger_entries WHERE id = ?", id);
        }
        createdLedgerEntryIds.clear();

        for (Long id : createdPaymentIds) {
            jdbcTemplate.update("DELETE FROM payments WHERE id = ?", id);
        }
        createdPaymentIds.clear();

        for (Long id : createdBookingIds) {
            jdbcTemplate.update("DELETE FROM bookings WHERE id = ?", id);
        }
        createdBookingIds.clear();

        for (Long id : createdCategoryIds) {
            jdbcTemplate.update("DELETE FROM category_rates WHERE category_id = ?", id);
            jdbcTemplate.update("DELETE FROM categories WHERE id = ?", id);
        }
        createdCategoryIds.clear();

        for (Long uid : createdUserIds) {
            jdbcTemplate.update("DELETE FROM helper_profiles WHERE user_id = ?", uid);
            jdbcTemplate.update("DELETE FROM admin_credentials WHERE user_id = ?", uid);
            jdbcTemplate.update("DELETE FROM users WHERE id = ?", uid);
        }
        createdUserIds.clear();
    }

    @Test
    @DisplayName("D1-1. getDashboard without auth returns 401 Unauthorized")
    void getDashboard_withoutToken_returns401() throws Exception {
        mockMvc.perform(get("/api/v1/admin/dashboard"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    @DisplayName("D1-2. getDashboard with Customer or Helper role returns 403 Forbidden")
    void getDashboard_forbiddenForCustomerOrHelper_returns403() throws Exception {
        String custToken = AdminTestSupport.generateToken(jwtEncoder, issuer, appAudience, 999991L, "CUSTOMER");
        String helperToken = AdminTestSupport.generateToken(jwtEncoder, issuer, appAudience, 999992L, "HELPER");

        mockMvc.perform(get("/api/v1/admin/dashboard")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + custToken))
                .andExpect(status().isForbidden());

        mockMvc.perform(get("/api/v1/admin/dashboard")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + helperToken))
                .andExpect(status().isForbidden());
    }

    @Test
    @DisplayName("D1-3. getDashboard default date range returns 200 with zero-safe structured metrics")
    void getDashboard_defaultRange_returns200AndValidStructure() throws Exception {
        MvcResult result = mockMvc.perform(get("/api/v1/admin/dashboard")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + activeAdminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.customers").isMap())
                .andExpect(jsonPath("$.customers.total").isNumber())
                .andExpect(jsonPath("$.customers.active").isNumber())
                .andExpect(jsonPath("$.customers.blocked").isNumber())
                .andExpect(jsonPath("$.customers.newInRange").isNumber())
                .andExpect(jsonPath("$.helpers").isMap())
                .andExpect(jsonPath("$.helpers.total").isNumber())
                .andExpect(jsonPath("$.helpers.byApprovalStatus.PENDING_APPROVAL").isNumber())
                .andExpect(jsonPath("$.helpers.byApprovalStatus.APPROVED").isNumber())
                .andExpect(jsonPath("$.helpers.byApprovalStatus.REJECTED").isNumber())
                .andExpect(jsonPath("$.helpers.byApprovalStatus.SUSPENDED").isNumber())
                .andExpect(jsonPath("$.helpers.activeAccounts").isNumber())
                .andExpect(jsonPath("$.helpers.newInRange").isNumber())
                .andExpect(jsonPath("$.kyc").isMap())
                .andExpect(jsonPath("$.kyc.pendingReview").isNumber())
                .andExpect(jsonPath("$.kyc.inReview").isNumber())
                .andExpect(jsonPath("$.kyc.approved").isNumber())
                .andExpect(jsonPath("$.kyc.rejected").isNumber())
                .andExpect(jsonPath("$.kyc.draft").isNumber())
                .andExpect(jsonPath("$.bookings").isMap())
                .andExpect(jsonPath("$.bookings.total").isNumber())
                .andExpect(jsonPath("$.bookings.byStatus.SEARCHING").isNumber())
                .andExpect(jsonPath("$.bookings.byStatus.COMPLETED").isNumber())
                .andExpect(jsonPath("$.bookings.createdInRange").isNumber())
                .andExpect(jsonPath("$.bookings.completedInRange").isNumber())
                .andExpect(jsonPath("$.payments").isMap())
                .andExpect(jsonPath("$.payments.countByStatus.SUCCESS").isNumber())
                .andExpect(jsonPath("$.payments.paidInRangeCount").isNumber())
                .andExpect(jsonPath("$.payments.grossCollectedInRange").isNumber())
                .andExpect(jsonPath("$.payments.failedInRange").isNumber())
                .andExpect(jsonPath("$.earnings").isMap())
                .andExpect(jsonPath("$.earnings.platformCommissionInRange").isNumber())
                .andExpect(jsonPath("$.earnings.gatewayFeesInRange").isNumber())
                .andExpect(jsonPath("$.earnings.helperEarningsInRange").isNumber())
                .andExpect(jsonPath("$.catalog").isMap())
                .andExpect(jsonPath("$.catalog.activeCategories").isNumber())
                .andExpect(jsonPath("$.catalog.inactiveCategories").isNumber())
                .andExpect(jsonPath("$.catalog.categoriesWithoutCurrentRate").isNumber())
                .andExpect(jsonPath("$.generatedAt").isNotEmpty())
                .andExpect(jsonPath("$.range.from").isNotEmpty())
                .andExpect(jsonPath("$.range.to").isNotEmpty())
                .andReturn();

        JsonNode root = objectMapper.readTree(result.getResponse().getContentAsString());
        LocalDate to = LocalDate.parse(root.path("range").path("to").asText());
        LocalDate from = LocalDate.parse(root.path("range").path("from").asText());
        LocalDate todayKolkata = LocalDate.now(KOLKATA_ZONE);

        assertThat(to).isEqualTo(todayKolkata);
        assertThat(from).isEqualTo(todayKolkata.minusDays(30));
    }

    @Test
    @DisplayName("D1-4. getDashboard returns 400 INVALID_DATE_RANGE when from is after to")
    void getDashboard_invalidDateRange_fromAfterTo_returns400() throws Exception {
        mockMvc.perform(get("/api/v1/admin/dashboard")
                        .param("from", "2026-05-10")
                        .param("to", "2026-05-01")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + activeAdminToken))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_DATE_RANGE"));
    }

    @Test
    @DisplayName("D1-5. getDashboard returns 400 INVALID_DATE_RANGE when range exceeds 366 days")
    void getDashboard_invalidDateRange_exceeds366Days_returns400() throws Exception {
        mockMvc.perform(get("/api/v1/admin/dashboard")
                        .param("from", "2024-01-01")
                        .param("to", "2025-01-05")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + activeAdminToken))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_DATE_RANGE"));
    }

    @Test
    @DisplayName("D1-6. getDashboard counts and sums accurately for a controlled historical date range")
    void getDashboard_controlledHistoricalWindow_countsAndSumsAccurately() throws Exception {
        String testFrom = "1997-06-01";
        String testTo = "1997-06-30";

        // Pre-check window is zero
        mockMvc.perform(get("/api/v1/admin/dashboard")
                        .param("from", testFrom)
                        .param("to", testTo)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + activeAdminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.customers.newInRange").value(0))
                .andExpect(jsonPath("$.helpers.newInRange").value(0))
                .andExpect(jsonPath("$.bookings.createdInRange").value(0))
                .andExpect(jsonPath("$.bookings.completedInRange").value(0))
                .andExpect(jsonPath("$.payments.paidInRangeCount").value(0))
                .andExpect(jsonPath("$.payments.grossCollectedInRange").value(0.00))
                .andExpect(jsonPath("$.earnings.platformCommissionInRange").value(0.00))
                .andExpect(jsonPath("$.earnings.gatewayFeesInRange").value(0.00))
                .andExpect(jsonPath("$.earnings.helperEarningsInRange").value(0.00));

        // Seed data in 1997-06
        OffsetDateTime custCreated = OffsetDateTime.parse("1997-06-10T12:00:00+05:30");
        String custPhone = AdminTestSupport.nextPhoneNumber();
        Long custId = jdbcTemplate.queryForObject(
                "INSERT INTO users (phone, role, status, created_at) VALUES (?, CAST('CUSTOMER' AS user_role), CAST('ACTIVE' AS user_status), ?) RETURNING id",
                Long.class, custPhone, custCreated
        );
        createdUserIds.add(custId);

        OffsetDateTime helperCreated = OffsetDateTime.parse("1997-06-11T12:00:00+05:30");
        String helperPhone = AdminTestSupport.nextPhoneNumber();
        Long helperId = jdbcTemplate.queryForObject(
                "INSERT INTO users (phone, role, status, created_at) VALUES (?, CAST('HELPER' AS user_role), CAST('ACTIVE' AS user_status), ?) RETURNING id",
                Long.class, helperPhone, helperCreated
        );
        createdUserIds.add(helperId);
        jdbcTemplate.update(
                "INSERT INTO helper_profiles (user_id, full_name, approval_status) VALUES (?, 'Test Helper', CAST('APPROVED' AS helper_approval_status))",
                helperId
        );

        String catName = AdminTestSupport.nextCategoryName();
        Long categoryId = jdbcTemplate.queryForObject(
                "INSERT INTO categories (name, description, active) VALUES (?, 'Test Desc', true) RETURNING id",
                Long.class, catName
        );
        createdCategoryIds.add(categoryId);

        OffsetDateTime bookingCreated = OffsetDateTime.parse("1997-06-12T10:00:00+05:30");
        OffsetDateTime bookingCompleted = OffsetDateTime.parse("1997-06-12T12:00:00+05:30");
        Long bookingId = jdbcTemplate.queryForObject("""
                INSERT INTO bookings (
                    customer_id, helper_id, category_id, booking_type, status,
                    address_text, service_location, estimated_hours, hourly_rate_snapshot,
                    minimum_hours_snapshot, commission_percent_snapshot, estimate_amount,
                    created_at, updated_at
                ) VALUES (
                    ?, ?, ?, CAST('INSTANT' AS booking_type), CAST('COMPLETED' AS booking_status),
                    '456 Historical Rd', ST_SetSRID(ST_MakePoint(77.5946, 12.9716), 4326),
                    2.0, 375.00, 1.0, 20.00, 750.00,
                    ?, ?
                ) RETURNING id
                """, Long.class, custId, helperId, categoryId, bookingCreated, bookingCompleted);
        createdBookingIds.add(bookingId);

        OffsetDateTime paymentPaid = OffsetDateTime.parse("1997-06-12T12:05:00+05:30");
        Long paymentId = jdbcTemplate.queryForObject("""
                INSERT INTO payments (
                    booking_id, gateway, gateway_order_id, gateway_payment_id,
                    amount, currency, status, fee_amount, fee_tax_amount, paid_at, created_at, updated_at
                ) VALUES (
                    ?, 'RAZORPAY', 'order_hist_1', 'pay_hist_1',
                    750.00, 'INR', CAST('SUCCESS' AS payment_status), 15.00, 2.70, ?, ?, ?
                ) RETURNING id
                """, Long.class, bookingId, paymentPaid, bookingCreated, paymentPaid);
        createdPaymentIds.add(paymentId);

        Long commLedgerId = jdbcTemplate.queryForObject("""
                INSERT INTO ledger_entries (
                    payment_id, booking_id, entry_type, beneficiary, amount, created_at
                ) VALUES (
                    ?, ?, 'PLATFORM_COMMISSION', 'PLATFORM', 150.00, ?
                ) RETURNING id
                """, Long.class, paymentId, bookingId, paymentPaid);
        createdLedgerEntryIds.add(commLedgerId);

        Long helperLedgerId = jdbcTemplate.queryForObject("""
                INSERT INTO ledger_entries (
                    payment_id, booking_id, entry_type, beneficiary, user_id, amount, created_at
                ) VALUES (
                    ?, ?, 'HELPER_EARNING', 'HELPER', ?, 582.30, ?
                ) RETURNING id
                """, Long.class, paymentId, bookingId, helperId, paymentPaid);
        createdLedgerEntryIds.add(helperLedgerId);

        // Query again and verify counts and amounts in the range
        mockMvc.perform(get("/api/v1/admin/dashboard")
                        .param("from", testFrom)
                        .param("to", testTo)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + activeAdminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.customers.newInRange").value(1))
                .andExpect(jsonPath("$.helpers.newInRange").value(1))
                .andExpect(jsonPath("$.bookings.createdInRange").value(1))
                .andExpect(jsonPath("$.bookings.completedInRange").value(1))
                .andExpect(jsonPath("$.payments.paidInRangeCount").value(1))
                .andExpect(jsonPath("$.payments.grossCollectedInRange").value(750.00))
                .andExpect(jsonPath("$.earnings.platformCommissionInRange").value(150.00))
                .andExpect(jsonPath("$.earnings.gatewayFeesInRange").value(17.70))
                .andExpect(jsonPath("$.earnings.helperEarningsInRange").value(582.30))
                .andExpect(jsonPath("$.range.from").value(testFrom))
                .andExpect(jsonPath("$.range.to").value(testTo));
    }
}
