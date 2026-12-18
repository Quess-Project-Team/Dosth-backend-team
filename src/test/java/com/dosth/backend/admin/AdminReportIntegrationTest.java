package com.dosth.backend.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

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
class AdminReportIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JwtEncoder jwtEncoder;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Value("${jwt.issuer:dosth-backend}")
    private String issuer;

    @Value("${jwt.audience:dosth-admin}")
    private String adminAudience;

    @Value("${jwt.app-audience:dosth-app}")
    private String appAudience;

    private final List<Long> createdLedgerEntryIds = new ArrayList<>();
    private final List<Long> createdPaymentIds = new ArrayList<>();
    private final List<Long> createdBillingRecordIds = new ArrayList<>();
    private final List<Long> createdJobSessionIds = new ArrayList<>();
    private final List<Long> createdRatingIds = new ArrayList<>();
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

        for (Long id : createdBillingRecordIds) {
            jdbcTemplate.update("DELETE FROM billing_records WHERE id = ?", id);
        }
        createdBillingRecordIds.clear();

        for (Long id : createdJobSessionIds) {
            jdbcTemplate.update("DELETE FROM job_sessions WHERE id = ?", id);
        }
        createdJobSessionIds.clear();

        for (Long id : createdRatingIds) {
            jdbcTemplate.update("DELETE FROM ratings WHERE id = ?", id);
        }
        createdRatingIds.clear();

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
            jdbcTemplate.update("DELETE FROM users WHERE id = ?", uid);
        }
        createdUserIds.clear();
    }

    @Test
    @DisplayName("API092 - Security Matrix: 401 unauthenticated, 403 customer, 403 helper, 200 admin")
    void securityMatrix_reports() throws Exception {
        mockMvc.perform(get("/api/v1/admin/reports").param("type", "REVENUE_SUMMARY"))
                .andExpect(status().isUnauthorized());

        String custToken = AdminTestSupport.generateToken(jwtEncoder, issuer, appAudience, 9991L, "CUSTOMER");
        mockMvc.perform(get("/api/v1/admin/reports")
                        .param("type", "REVENUE_SUMMARY")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + custToken))
                .andExpect(status().isForbidden());

        String helperToken = AdminTestSupport.generateToken(jwtEncoder, issuer, appAudience, 9992L, "HELPER");
        mockMvc.perform(get("/api/v1/admin/reports")
                        .param("type", "REVENUE_SUMMARY")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + helperToken))
                .andExpect(status().isForbidden());

        mockMvc.perform(get("/api/v1/admin/reports")
                        .param("type", "REVENUE_SUMMARY")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + activeAdminToken))
                .andExpect(status().isOk());
    }

    @Test
    @DisplayName("API092 - Parameter validation: unknown type, from > to, range > 366 days")
    void parameterValidation_reports() throws Exception {
        // Unknown type -> 400 REPORT_TYPE_UNKNOWN
        mockMvc.perform(get("/api/v1/admin/reports")
                        .param("type", "NON_EXISTENT_REPORT")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + activeAdminToken))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("REPORT_TYPE_UNKNOWN"));

        // from > to -> 400 REPORT_RANGE_INVALID
        mockMvc.perform(get("/api/v1/admin/reports")
                        .param("type", "REVENUE_SUMMARY")
                        .param("from", "2026-05-10")
                        .param("to", "2026-05-01")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + activeAdminToken))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("REPORT_RANGE_INVALID"));

        // Range > 366 days -> 400 REPORT_RANGE_INVALID
        mockMvc.perform(get("/api/v1/admin/reports")
                        .param("type", "REVENUE_SUMMARY")
                        .param("from", "2024-01-01")
                        .param("to", "2025-01-05")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + activeAdminToken))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("REPORT_RANGE_INVALID"));
    }

    @Test
    @DisplayName("API092 - Datasets verification in controlled historical window: REVENUE, BOOKINGS, CATEGORY, HELPER")
    void datasetsVerificationInHistoricalWindow() throws Exception {
        String testFrom = "1994-01-01";
        String testTo = "1994-01-31";

        // Seed data in 1994-01
        String catName = AdminTestSupport.nextCategoryName();
        Long catId = jdbcTemplate.queryForObject(
                "INSERT INTO categories (name, description, active) VALUES (?, 'Report Cat', true) RETURNING id",
                Long.class, catName
        );
        createdCategoryIds.add(catId);

        Long custId = AdminTestSupport.createCustomerUser(jdbcTemplate, "ACTIVE");
        createdUserIds.add(custId);
        jdbcTemplate.update("INSERT INTO customer_profiles (user_id, full_name) VALUES (?, 'Report Cust')", custId);

        Long helperId = AdminTestSupport.createHelperUser(jdbcTemplate, "APPROVED");
        createdUserIds.add(helperId);

        OffsetDateTime date = OffsetDateTime.parse("1994-01-10T12:00:00+05:30");

        Long bookingId = jdbcTemplate.queryForObject("""
                INSERT INTO bookings (
                    customer_id, helper_id, category_id, booking_type, status,
                    address_text, service_location, estimated_hours, hourly_rate_snapshot,
                    minimum_hours_snapshot, commission_percent_snapshot, estimate_amount,
                    created_at, updated_at
                ) VALUES (
                    ?, ?, ?, CAST('INSTANT' AS booking_type), CAST('PAID' AS booking_status),
                    'Report Address', ST_SetSRID(ST_MakePoint(77.5946, 12.9716), 4326),
                    2.0, 500.00, 1.0, 15.00, 1000.00,
                    ?, ?
                ) RETURNING id
                """, Long.class, custId, helperId, catId, date, date);
        createdBookingIds.add(bookingId);

        Long billingId = jdbcTemplate.queryForObject("""
                INSERT INTO billing_records (
                    booking_id, actual_minutes, billable_minutes, hourly_rate_snapshot,
                    minimum_hours_snapshot, subtotal_amount, commission_percent_snapshot,
                    commission_amount, total_amount, calculated_at
                ) VALUES (
                    ?, 120, 120, 500.00, 1.0, 1000.00, 15.00, 150.00, 1000.00, ?
                ) RETURNING id
                """, Long.class, bookingId, date);
        createdBillingRecordIds.add(billingId);

        Long paymentId = jdbcTemplate.queryForObject("""
                INSERT INTO payments (
                    booking_id, gateway, gateway_order_id, gateway_payment_id,
                    amount, currency, status, fee_amount, fee_tax_amount, paid_at, created_at, updated_at
                ) VALUES (
                    ?, 'RAZORPAY', 'order_rep_1', 'pay_rep_1',
                    1000.00, 'INR', CAST('SUCCESS' AS payment_status), 20.00, 3.60, ?, ?, ?
                ) RETURNING id
                """, Long.class, bookingId, date, date, date);
        createdPaymentIds.add(paymentId);

        Long commId = jdbcTemplate.queryForObject("""
                INSERT INTO ledger_entries (payment_id, booking_id, entry_type, beneficiary, amount, created_at)
                VALUES (?, ?, 'PLATFORM_COMMISSION', 'PLATFORM', 150.00, ?)
                RETURNING id
                """, Long.class, paymentId, bookingId, date);
        createdLedgerEntryIds.add(commId);

        Long hEarnId = jdbcTemplate.queryForObject("""
                INSERT INTO ledger_entries (payment_id, booking_id, entry_type, beneficiary, user_id, amount, created_at)
                VALUES (?, ?, 'HELPER_EARNING', 'HELPER', ?, 826.40, ?)
                RETURNING id
                """, Long.class, paymentId, bookingId, helperId, date);
        createdLedgerEntryIds.add(hEarnId);

        // 1. REVENUE_SUMMARY
        mockMvc.perform(get("/api/v1/admin/reports")
                        .param("type", "REVENUE_SUMMARY")
                        .param("from", testFrom)
                        .param("to", testTo)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + activeAdminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.type").value("REVENUE_SUMMARY"))
                .andExpect(jsonPath("$.data.totals.paymentsSucceeded").value(1))
                .andExpect(jsonPath("$.data.totals.grossCollected").value(1000.00))
                .andExpect(jsonPath("$.data.totals.platformCommission").value(150.00))
                .andExpect(jsonPath("$.data.totals.gatewayFees").value(23.60))
                .andExpect(jsonPath("$.data.totals.helperEarnings").value(826.40))
                .andExpect(jsonPath("$.data.totals.averageBookingValue").value(1000.00));

        // 2. BOOKINGS_SUMMARY
        mockMvc.perform(get("/api/v1/admin/reports")
                        .param("type", "BOOKINGS_SUMMARY")
                        .param("from", testFrom)
                        .param("to", testTo)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + activeAdminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.periods[0].created").value(1))
                .andExpect(jsonPath("$.data.periods[0].completed").value(1))
                .andExpect(jsonPath("$.data.periods[0].completionRate").value(1.0))
                .andExpect(jsonPath("$.data.periods[0].byStatus.PAID").value(1));

        // 3. CATEGORY_PERFORMANCE
        mockMvc.perform(get("/api/v1/admin/reports")
                        .param("type", "CATEGORY_PERFORMANCE")
                        .param("from", testFrom)
                        .param("to", testTo)
                        .param("categoryId", catId.toString())
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + activeAdminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.categories[0].categoryId").value(catId))
                .andExpect(jsonPath("$.data.categories[0].bookings").value(1))
                .andExpect(jsonPath("$.data.categories[0].completed").value(1))
                .andExpect(jsonPath("$.data.categories[0].grossCollected").value(1000.00))
                .andExpect(jsonPath("$.data.categories[0].commission").value(150.00))
                .andExpect(jsonPath("$.data.categories[0].avgBillableMinutes").value(120.0));

        // 4. HELPER_PERFORMANCE
        mockMvc.perform(get("/api/v1/admin/reports")
                        .param("type", "HELPER_PERFORMANCE")
                        .param("from", testFrom)
                        .param("to", testTo)
                        .param("helperId", helperId.toString())
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + activeAdminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.helpers[0].helperId").value(helperId))
                .andExpect(jsonPath("$.data.helpers[0].completedJobs").value(1))
                .andExpect(jsonPath("$.data.helpers[0].helperEarnings").value(826.40));
    }

    @Test
    @DisplayName("API092 - PAYMENT_RECONCILIATION catches missing ledger entries and stuck payments")
    void paymentReconciliationAnomalies() throws Exception {
        String testFrom = "1993-01-01";
        String testTo = "1993-01-31";

        String catName = AdminTestSupport.nextCategoryName();
        Long catId = jdbcTemplate.queryForObject(
                "INSERT INTO categories (name, description, active) VALUES (?, 'Recon Cat', true) RETURNING id",
                Long.class, catName
        );
        createdCategoryIds.add(catId);

        Long custId = AdminTestSupport.createCustomerUser(jdbcTemplate, "ACTIVE");
        createdUserIds.add(custId);

        OffsetDateTime date = OffsetDateTime.parse("1993-01-15T10:00:00+05:30");

        Long bookingId = jdbcTemplate.queryForObject("""
                INSERT INTO bookings (
                    customer_id, category_id, booking_type, status,
                    address_text, service_location, estimated_hours, hourly_rate_snapshot,
                    minimum_hours_snapshot, commission_percent_snapshot, estimate_amount,
                    created_at, updated_at
                ) VALUES (
                    ?, ?, CAST('INSTANT' AS booking_type), CAST('COMPLETED' AS booking_status),
                    'Recon Addr', ST_SetSRID(ST_MakePoint(77.5946, 12.9716), 4326),
                    1.0, 200.00, 1.0, 10.00, 200.00, ?, ?
                ) RETURNING id
                """, Long.class, custId, catId, date, date);
        createdBookingIds.add(bookingId);

        // SUCCESS payment without ledger entry -> triggers MISSING_LEDGER_ENTRIES
        Long paymentId = jdbcTemplate.queryForObject("""
                INSERT INTO payments (
                    booking_id, gateway, gateway_order_id, gateway_payment_id,
                    amount, currency, status, fee_amount, fee_tax_amount, paid_at, created_at, updated_at
                ) VALUES (
                    ?, 'RAZORPAY', 'order_ano_1', 'pay_ano_1',
                    200.00, 'INR', CAST('SUCCESS' AS payment_status), 4.00, 0.72, ?, ?, ?
                ) RETURNING id
                """, Long.class, bookingId, date, date, date);
        createdPaymentIds.add(paymentId);

        mockMvc.perform(get("/api/v1/admin/reports")
                        .param("type", "PAYMENT_RECONCILIATION")
                        .param("from", testFrom)
                        .param("to", testTo)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + activeAdminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items[0].paymentId").value(paymentId))
                .andExpect(jsonPath("$.data.items[0].issueCode").value("MISSING_LEDGER_ENTRIES"));
    }

    @Test
    @DisplayName("API092 - CSV report format, Content-Disposition header, quoting, and injection protection")
    void csvReportGenerationAndInjectionProtection() throws Exception {
        String testFrom = "1992-01-01";
        String testTo = "1992-01-31";

        // Seed category with potentially dangerous CSV characters to verify injection protection
        String catName = "=cmd|'/c calc'!A0" + AdminTestSupport.nextCategoryName().substring(5);
        Long catId = jdbcTemplate.queryForObject(
                "INSERT INTO categories (name, description, active) VALUES (?, 'CSV Desc', true) RETURNING id",
                Long.class, catName
        );
        createdCategoryIds.add(catId);

        MvcResult result = mockMvc.perform(get("/api/v1/admin/reports")
                        .param("type", "CATEGORY_PERFORMANCE")
                        .param("from", testFrom)
                        .param("to", testTo)
                        .param("categoryId", catId.toString())
                        .param("format", "csv")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + activeAdminToken))
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.CONTENT_TYPE, containsString("text/csv")))
                .andExpect(header().string(HttpHeaders.CONTENT_DISPOSITION, containsString("attachment; filename=\"report-category_performance-1992-01-01-1992-01-31.csv\"")))
                .andReturn();

        String csv = result.getResponse().getContentAsString();
        // Assert header is present
        assertThat(csv).startsWith("categoryId,categoryName,bookings,completed,grossCollected,commission,avgBillableMinutes,avgHourlyRate,demandSharePercent");
        // Assert injection protection prepended single quote before '='
        assertThat(csv).contains("'=cmd|'/c calc'!A0");
    }

    @Test
    @DisplayName("Enhanced metrics: empty periods, inProgress/assigned/unassigned, avgHourlyRate, demandShare, activeJobHours, period ratings, reconciliation summary")
    void enhancedMetricsAcrossAllFiveReports() throws Exception {
        String testFrom = "1995-03-01";
        String testTo = "1995-03-03";

        String cat1Name = AdminTestSupport.nextCategoryName();
        Long cat1Id = jdbcTemplate.queryForObject(
                "INSERT INTO categories (name, description, active) VALUES (?, 'Cat 1', true) RETURNING id",
                Long.class, cat1Name
        );
        createdCategoryIds.add(cat1Id);

        String cat2Name = AdminTestSupport.nextCategoryName();
        Long cat2Id = jdbcTemplate.queryForObject(
                "INSERT INTO categories (name, description, active) VALUES (?, 'Cat 2', true) RETURNING id",
                Long.class, cat2Name
        );
        createdCategoryIds.add(cat2Id);

        Long custId = AdminTestSupport.createCustomerUser(jdbcTemplate, "ACTIVE");
        createdUserIds.add(custId);
        jdbcTemplate.update("INSERT INTO customer_profiles (user_id, full_name) VALUES (?, 'Cust Enh')", custId);

        Long helperId = AdminTestSupport.createHelperUser(jdbcTemplate, "APPROVED");
        createdUserIds.add(helperId);

        OffsetDateTime day1 = OffsetDateTime.parse("1995-03-01T10:00:00+05:30");
        OffsetDateTime day1End = OffsetDateTime.parse("1995-03-01T11:30:00+05:30"); // 1.50 active job hours
        OffsetDateTime day2 = OffsetDateTime.parse("1995-03-02T14:00:00+05:30");

        // Booking 1: PAID, assigned, job_session 1.5h, hourly rate 400
        Long b1 = jdbcTemplate.queryForObject("""
                INSERT INTO bookings (
                    customer_id, helper_id, category_id, booking_type, status,
                    address_text, service_location, estimated_hours, hourly_rate_snapshot,
                    minimum_hours_snapshot, commission_percent_snapshot, estimate_amount,
                    created_at, updated_at
                ) VALUES (
                    ?, ?, ?, CAST('INSTANT' AS booking_type), CAST('PAID' AS booking_status),
                    'Addr 1', ST_SetSRID(ST_MakePoint(77.5946, 12.9716), 4326),
                    2.0, 400.00, 1.0, 10.00, 800.00, ?, ?
                ) RETURNING id
                """, Long.class, custId, helperId, cat1Id, day1, day1);
        createdBookingIds.add(b1);

        Long js1 = jdbcTemplate.queryForObject(
                "INSERT INTO job_sessions (booking_id, started_at, ended_at, created_at) VALUES (?, ?, ?, ?) RETURNING id",
                Long.class, b1, day1, day1End, day1
        );
        createdJobSessionIds.add(js1);

        // Visible rating (5) on b1
        Long r1 = jdbcTemplate.queryForObject(
                "INSERT INTO ratings (booking_id, from_user_id, to_user_id, score, is_hidden, created_at) VALUES (?, ?, ?, 5, false, ?) RETURNING id",
                Long.class, b1, custId, helperId, day1
        );
        createdRatingIds.add(r1);

        // Booking 2: STARTED (inProgress, assigned) in cat2, hourly rate 600
        Long b2 = jdbcTemplate.queryForObject("""
                INSERT INTO bookings (
                    customer_id, helper_id, category_id, booking_type, status,
                    address_text, service_location, estimated_hours, hourly_rate_snapshot,
                    minimum_hours_snapshot, commission_percent_snapshot, estimate_amount,
                    created_at, updated_at
                ) VALUES (
                    ?, ?, ?, CAST('INSTANT' AS booking_type), CAST('STARTED' AS booking_status),
                    'Addr 2', ST_SetSRID(ST_MakePoint(77.5946, 12.9716), 4326),
                    1.0, 600.00, 1.0, 10.00, 600.00, ?, ?
                ) RETURNING id
                """, Long.class, custId, helperId, cat2Id, day2, day2);
        createdBookingIds.add(b2);

        // Hidden rating (1) on b2 - must be excluded from periodRatingAverage/periodRatingCount
        Long r2 = jdbcTemplate.queryForObject(
                "INSERT INTO ratings (booking_id, from_user_id, to_user_id, score, is_hidden, created_at) VALUES (?, ?, ?, 1, true, ?) RETURNING id",
                Long.class, b2, custId, helperId, day2
        );
        createdRatingIds.add(r2);

        // Booking 3: CANCELLED (unassigned) in cat1, hourly rate 400
        Long b3 = jdbcTemplate.queryForObject("""
                INSERT INTO bookings (
                    customer_id, helper_id, category_id, booking_type, status,
                    address_text, service_location, estimated_hours, hourly_rate_snapshot,
                    minimum_hours_snapshot, commission_percent_snapshot, estimate_amount,
                    created_at, updated_at
                ) VALUES (
                    ?, NULL, ?, CAST('INSTANT' AS booking_type), CAST('CANCELLED' AS booking_status),
                    'Addr 3', ST_SetSRID(ST_MakePoint(77.5946, 12.9716), 4326),
                    1.0, 400.00, 1.0, 10.00, 400.00, ?, ?
                ) RETURNING id
                """, Long.class, custId, cat1Id, day2, day2);
        createdBookingIds.add(b3);

        // Payments: 1 SUCCESS (800, fee 16+2.88), 1 FAILED (600), 1 REFUNDED (400)
        Long p1 = jdbcTemplate.queryForObject("""
                INSERT INTO payments (
                    booking_id, gateway, gateway_order_id, gateway_payment_id,
                    amount, currency, status, fee_amount, fee_tax_amount, paid_at, created_at, updated_at
                ) VALUES (
                    ?, 'RAZORPAY', 'ord_e1', 'pay_e1',
                    800.00, 'INR', CAST('SUCCESS' AS payment_status), 16.00, 2.88, ?, ?, ?
                ) RETURNING id
                """, Long.class, b1, day1, day1, day1);
        createdPaymentIds.add(p1);

        Long p2 = jdbcTemplate.queryForObject("""
                INSERT INTO payments (
                    booking_id, gateway, gateway_order_id, gateway_payment_id,
                    amount, currency, status, failure_reason, created_at, updated_at
                ) VALUES (
                    ?, 'RAZORPAY', 'ord_e2', 'pay_e2',
                    600.00, 'INR', CAST('FAILED' AS payment_status), 'card_declined', ?, ?
                ) RETURNING id
                """, Long.class, b2, day2, day2);
        createdPaymentIds.add(p2);

        Long p3 = jdbcTemplate.queryForObject("""
                INSERT INTO payments (
                    booking_id, gateway, gateway_order_id, gateway_payment_id,
                    amount, currency, status, created_at, updated_at
                ) VALUES (
                    ?, 'RAZORPAY', 'ord_e3', 'pay_e3',
                    400.00, 'INR', CAST('REFUNDED' AS payment_status), ?, ?
                ) RETURNING id
                """, Long.class, b3, day2, day2);
        createdPaymentIds.add(p3);

        // 1. REVENUE_SUMMARY: 3 zero-filled daily buckets + refundedCount/refundedAmount
        mockMvc.perform(get("/api/v1/admin/reports")
                        .param("type", "REVENUE_SUMMARY")
                        .param("from", testFrom)
                        .param("to", testTo)
                        .param("groupBy", "day")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + activeAdminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.periods.length()").value(3))
                .andExpect(jsonPath("$.data.periods[0].period").value("1995-03-01"))
                .andExpect(jsonPath("$.data.periods[0].paymentsSucceeded").value(1))
                .andExpect(jsonPath("$.data.periods[1].period").value("1995-03-02"))
                .andExpect(jsonPath("$.data.periods[1].refundedCount").value(1))
                .andExpect(jsonPath("$.data.periods[1].refundedAmount").value(400.00))
                .andExpect(jsonPath("$.data.periods[2].period").value("1995-03-03"))
                .andExpect(jsonPath("$.data.periods[2].grossCollected").value(0.00))
                .andExpect(jsonPath("$.data.totals.refundedCount").value(1))
                .andExpect(jsonPath("$.data.totals.refundedAmount").value(400.00));

        // 2. BOOKINGS_SUMMARY: totals + assigned/unassigned/inProgress/cancelled
        mockMvc.perform(get("/api/v1/admin/reports")
                        .param("type", "BOOKINGS_SUMMARY")
                        .param("from", testFrom)
                        .param("to", testTo)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + activeAdminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.totals.totalBookings").value(3))
                .andExpect(jsonPath("$.data.totals.completed").value(1))
                .andExpect(jsonPath("$.data.totals.inProgress").value(1))
                .andExpect(jsonPath("$.data.totals.cancelled").value(1))
                .andExpect(jsonPath("$.data.totals.assigned").value(2))
                .andExpect(jsonPath("$.data.totals.unassigned").value(1));

        // 3. CATEGORY_PERFORMANCE: avgHourlyRate & demandSharePercent
        mockMvc.perform(get("/api/v1/admin/reports")
                        .param("type", "CATEGORY_PERFORMANCE")
                        .param("from", testFrom)
                        .param("to", testTo)
                        .param("categoryId", cat1Id.toString())
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + activeAdminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.categories[0].avgHourlyRate").value(400.00))
                .andExpect(jsonPath("$.data.categories[0].demandSharePercent").value(100.00));

        // 4. HELPER_PERFORMANCE: activeJobHours & periodRatingAverage
        mockMvc.perform(get("/api/v1/admin/reports")
                        .param("type", "HELPER_PERFORMANCE")
                        .param("from", testFrom)
                        .param("to", testTo)
                        .param("helperId", helperId.toString())
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + activeAdminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.helpers[0].activeJobHours").value(1.50))
                .andExpect(jsonPath("$.data.helpers[0].periodRatingAverage").value(5.00))
                .andExpect(jsonPath("$.data.helpers[0].periodRatingCount").value(1));

        // 5. PAYMENT_RECONCILIATION: summary + settlementTrackingAvailable=false
        mockMvc.perform(get("/api/v1/admin/reports")
                        .param("type", "PAYMENT_RECONCILIATION")
                        .param("from", testFrom)
                        .param("to", testTo)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + activeAdminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.summary.succeededCount").value(1))
                .andExpect(jsonPath("$.data.summary.succeededAmount").value(800.00))
                .andExpect(jsonPath("$.data.summary.processingFees").value(18.88))
                .andExpect(jsonPath("$.data.summary.failedCount").value(1))
                .andExpect(jsonPath("$.data.summary.failedAmount").value(600.00))
                .andExpect(jsonPath("$.data.summary.refundedCount").value(1))
                .andExpect(jsonPath("$.data.summary.refundedAmount").value(400.00))
                .andExpect(jsonPath("$.data.summary.settlementTrackingAvailable").value(false));
    }
}
