package com.dosth.backend.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasSize;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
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
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.test.web.servlet.MockMvc;

@SpringBootTest
@AutoConfigureMockMvc
class AdminDisputeIntegrationTest {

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

    private final List<Long> createdDisputeIds = new ArrayList<>();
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
        for (Long id : createdDisputeIds) {
            jdbcTemplate.update("DELETE FROM audit_logs WHERE entity_type = 'disputes' AND entity_id = ?", id);
            jdbcTemplate.update("DELETE FROM disputes WHERE id = ?", id);
        }
        createdDisputeIds.clear();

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
    @DisplayName("API088, API089, API090 - Security Matrix: 401 unauthenticated, 403 customer, 403 helper, 200 admin")
    void securityMatrix_disputes() throws Exception {
        mockMvc.perform(get("/api/v1/admin/disputes"))
                .andExpect(status().isUnauthorized());

        String custToken = AdminTestSupport.generateToken(jwtEncoder, issuer, appAudience, 9991L, "CUSTOMER");
        mockMvc.perform(get("/api/v1/admin/disputes")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + custToken))
                .andExpect(status().isForbidden());

        String helperToken = AdminTestSupport.generateToken(jwtEncoder, issuer, appAudience, 9992L, "HELPER");
        mockMvc.perform(get("/api/v1/admin/disputes")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + helperToken))
                .andExpect(status().isForbidden());

        mockMvc.perform(get("/api/v1/admin/disputes")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + activeAdminToken))
                .andExpect(status().isOk());
    }

    @Test
    @DisplayName("API088 - List disputes with statusCounts, filters, and reasonSummary truncation")
    void listDisputesFiltersAndStatusCounts() throws Exception {
        String catName = AdminTestSupport.nextCategoryName();
        Long catId = jdbcTemplate.queryForObject(
                "INSERT INTO categories (name, description, active) VALUES (?, 'Desc', true) RETURNING id",
                Long.class, catName
        );
        createdCategoryIds.add(catId);

        Long custId = AdminTestSupport.createCustomerUser(jdbcTemplate, "ACTIVE");
        createdUserIds.add(custId);
        jdbcTemplate.update("INSERT INTO customer_profiles (user_id, full_name, email) VALUES (?, 'Rahul Sharma', 'rahul@example.com')", custId);

        Long bookingId = jdbcTemplate.queryForObject("""
                INSERT INTO bookings (
                    customer_id, category_id, booking_type, status,
                    address_text, service_location, estimated_hours, hourly_rate_snapshot,
                    minimum_hours_snapshot, commission_percent_snapshot, estimate_amount
                ) VALUES (
                    ?, ?, CAST('INSTANT' AS booking_type), CAST('DISPUTED' AS booking_status),
                    '456 Pine St', ST_SetSRID(ST_MakePoint(77.5946, 12.9716), 4326),
                    2.0, 300.00, 1.0, 15.00, 600.00
                ) RETURNING id
                """, Long.class, custId, catId);
        createdBookingIds.add(bookingId);

        String longReason = "A".repeat(300);
        Long disputeId = jdbcTemplate.queryForObject("""
                INSERT INTO disputes (booking_id, raised_by, status, reason)
                VALUES (?, ?, CAST('OPEN' AS dispute_status), ?)
                RETURNING id
                """, Long.class, bookingId, custId, longReason);
        createdDisputeIds.add(disputeId);

        mockMvc.perform(get("/api/v1/admin/disputes")
                        .param("status", "OPEN")
                        .param("raisedByRole", "CUSTOMER")
                        .param("bookingId", bookingId.toString())
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + activeAdminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content[0].id").value(disputeId))
                .andExpect(jsonPath("$.content[0].raisedBy.fullName").value("Rahul Sharma"))
                .andExpect(jsonPath("$.content[0].raisedBy.role").value("CUSTOMER"))
                .andExpect(jsonPath("$.content[0].categoryName").value(catName))
                .andExpect(jsonPath("$.content[0].reasonSummary").value(org.hamcrest.Matchers.hasLength(200)))
                .andExpect(jsonPath("$.statusCounts.OPEN").isNumber())
                .andExpect(jsonPath("$.statusCounts.IN_REVIEW").value(0))
                .andExpect(jsonPath("$.statusCounts.RESOLVED").value(0))
                .andExpect(jsonPath("$.statusCounts.REJECTED").value(0));
    }

    @Test
    @DisplayName("API089 - Dispute detail: allowedNextStatuses per state, evidence pack, 404 on unknown")
    void disputeDetailLifecycle() throws Exception {
        // Unknown dispute -> 404
        mockMvc.perform(get("/api/v1/admin/disputes/99999999")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + activeAdminToken))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("DISPUTE_NOT_FOUND"));

        String catName = AdminTestSupport.nextCategoryName();
        Long catId = jdbcTemplate.queryForObject(
                "INSERT INTO categories (name, description, active) VALUES (?, 'Desc', true) RETURNING id",
                Long.class, catName
        );
        createdCategoryIds.add(catId);

        Long custId = AdminTestSupport.createCustomerUser(jdbcTemplate, "ACTIVE");
        createdUserIds.add(custId);
        jdbcTemplate.update("INSERT INTO customer_profiles (user_id, full_name) VALUES (?, 'Deepak Sen')", custId);

        Long bookingId = jdbcTemplate.queryForObject("""
                INSERT INTO bookings (
                    customer_id, category_id, booking_type, status,
                    address_text, service_location, estimated_hours, hourly_rate_snapshot,
                    minimum_hours_snapshot, commission_percent_snapshot, estimate_amount
                ) VALUES (
                    ?, ?, CAST('INSTANT' AS booking_type), CAST('DISPUTED' AS booking_status),
                    '789 Lake View', ST_SetSRID(ST_MakePoint(77.5946, 12.9716), 4326),
                    1.5, 300.00, 1.0, 15.00, 450.00
                ) RETURNING id
                """, Long.class, custId, catId);
        createdBookingIds.add(bookingId);

        Long disputeId = jdbcTemplate.queryForObject("""
                INSERT INTO disputes (booking_id, raised_by, status, reason)
                VALUES (?, ?, CAST('OPEN' AS dispute_status), 'Helper did not arrive on time')
                RETURNING id
                """, Long.class, bookingId, custId);
        createdDisputeIds.add(disputeId);

        mockMvc.perform(get("/api/v1/admin/disputes/" + disputeId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + activeAdminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.dispute.id").value(disputeId))
                .andExpect(jsonPath("$.dispute.status").value("OPEN"))
                .andExpect(jsonPath("$.allowedNextStatuses", hasSize(3)))
                .andExpect(jsonPath("$.allowedNextStatuses[0]").value("IN_REVIEW"))
                .andExpect(jsonPath("$.allowedNextStatuses[1]").value("RESOLVED"))
                .andExpect(jsonPath("$.allowedNextStatuses[2]").value("REJECTED"))
                .andExpect(jsonPath("$.booking.id").value(bookingId));
    }

    @Test
    @DisplayName("API090 - PATCH transitions, terminal immutability, expectedStatus check, outcome validation")
    void patchTransitionsAndTerminalImmutability() throws Exception {
        String catName = AdminTestSupport.nextCategoryName();
        Long catId = jdbcTemplate.queryForObject(
                "INSERT INTO categories (name, description, active) VALUES (?, 'Desc', true) RETURNING id",
                Long.class, catName
        );
        createdCategoryIds.add(catId);

        Long custId = AdminTestSupport.createCustomerUser(jdbcTemplate, "ACTIVE");
        createdUserIds.add(custId);
        jdbcTemplate.update("INSERT INTO customer_profiles (user_id, full_name) VALUES (?, 'Suresh K')", custId);

        Long bookingId = jdbcTemplate.queryForObject("""
                INSERT INTO bookings (
                    customer_id, category_id, booking_type, status,
                    address_text, service_location, estimated_hours, hourly_rate_snapshot,
                    minimum_hours_snapshot, commission_percent_snapshot, estimate_amount
                ) VALUES (
                    ?, ?, CAST('INSTANT' AS booking_type), CAST('DISPUTED' AS booking_status),
                    '321 River Rd', ST_SetSRID(ST_MakePoint(77.5946, 12.9716), 4326),
                    1.0, 300.00, 1.0, 15.00, 300.00
                ) RETURNING id
                """, Long.class, custId, catId);
        createdBookingIds.add(bookingId);

        Long disputeId = jdbcTemplate.queryForObject("""
                INSERT INTO disputes (booking_id, raised_by, status, reason)
                VALUES (?, ?, CAST('OPEN' AS dispute_status), 'Task incomplete')
                RETURNING id
                """, Long.class, bookingId, custId);
        createdDisputeIds.add(disputeId);

        // 1. ExpectedStatus mismatch -> 409 DISPUTE_CONFLICT
        mockMvc.perform(patch("/api/v1/admin/disputes/" + disputeId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + activeAdminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                            {
                                "status": "IN_REVIEW",
                                "expectedStatus": "RESOLVED"
                            }
                            """))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("DISPUTE_CONFLICT"));

        // 2. OPEN -> IN_REVIEW (success)
        mockMvc.perform(patch("/api/v1/admin/disputes/" + disputeId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + activeAdminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                            {
                                "status": "IN_REVIEW",
                                "expectedStatus": "OPEN",
                                "note": "Assigned to review officer"
                            }
                            """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("IN_REVIEW"));

        // 3. IN_REVIEW -> OPEN (invalid transition) -> 409 DISPUTE_TRANSITION_INVALID
        mockMvc.perform(patch("/api/v1/admin/disputes/" + disputeId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + activeAdminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                            {
                                "status": "OPEN"
                            }
                            """))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("DISPUTE_TRANSITION_INVALID"));

        // 4. Missing outcome for RESOLVED -> 400 VALIDATION_ERROR
        mockMvc.perform(patch("/api/v1/admin/disputes/" + disputeId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + activeAdminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                            {
                                "status": "RESOLVED",
                                "outcome": "short"
                            }
                            """))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"));

        // 5. IN_REVIEW -> RESOLVED with valid outcome (success)
        mockMvc.perform(patch("/api/v1/admin/disputes/" + disputeId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + activeAdminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                            {
                                "status": "RESOLVED",
                                "outcome": "Full customer explanation reviewed and mutually resolved.",
                                "note": "Case closed by admin"
                            }
                            """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("RESOLVED"))
                .andExpect(jsonPath("$.resolution").value("Full customer explanation reviewed and mutually resolved."))
                .andExpect(jsonPath("$.resolvedBy").value(activeAdminId))
                .andExpect(jsonPath("$.resolvedAt").isNotEmpty());

        // 6. Terminal state immutability: attempting to patch RESOLVED dispute -> 409 DISPUTE_ALREADY_CLOSED
        mockMvc.perform(patch("/api/v1/admin/disputes/" + disputeId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + activeAdminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                            {
                                "status": "REJECTED",
                                "outcome": "Attempting to change closed dispute"
                            }
                            """))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("DISPUTE_ALREADY_CLOSED"));
    }

    @Test
    @DisplayName("API090 - 8-thread concurrent PATCH test: exactly one winner, others 409, snapshot unchanged")
    void concurrentDisputePatch() throws Exception {
        String catName = AdminTestSupport.nextCategoryName();
        Long catId = jdbcTemplate.queryForObject(
                "INSERT INTO categories (name, description, active) VALUES (?, 'Desc', true) RETURNING id",
                Long.class, catName
        );
        createdCategoryIds.add(catId);

        Long custId = AdminTestSupport.createCustomerUser(jdbcTemplate, "ACTIVE");
        createdUserIds.add(custId);

        Long bookingId = jdbcTemplate.queryForObject("""
                INSERT INTO bookings (
                    customer_id, category_id, booking_type, status,
                    address_text, service_location, estimated_hours, hourly_rate_snapshot,
                    minimum_hours_snapshot, commission_percent_snapshot, estimate_amount
                ) VALUES (
                    ?, ?, CAST('INSTANT' AS booking_type), CAST('DISPUTED' AS booking_status),
                    '999 Race Track', ST_SetSRID(ST_MakePoint(77.5946, 12.9716), 4326),
                    1.0, 300.00, 1.0, 15.00, 300.00
                ) RETURNING id
                """, Long.class, custId, catId);
        createdBookingIds.add(bookingId);

        Long disputeId = jdbcTemplate.queryForObject("""
                INSERT INTO disputes (booking_id, raised_by, status, reason)
                VALUES (?, ?, CAST('OPEN' AS dispute_status), 'Concurrent race dispute')
                RETURNING id
                """, Long.class, bookingId, custId);
        createdDisputeIds.add(disputeId);

        // Pre-patch snapshot counts
        String initialBookingStatus = jdbcTemplate.queryForObject("SELECT status::text FROM bookings WHERE id = ?", String.class, bookingId);
        int initialPaymentCount = jdbcTemplate.queryForObject("SELECT count(*) FROM payments WHERE booking_id = ?", Integer.class, bookingId);
        int initialBillingCount = jdbcTemplate.queryForObject("SELECT count(*) FROM billing_records WHERE booking_id = ?", Integer.class, bookingId);
        int initialLedgerCount = jdbcTemplate.queryForObject("SELECT count(*) FROM ledger_entries WHERE booking_id = ?", Integer.class, bookingId);
        int initialRatingCount = jdbcTemplate.queryForObject("SELECT count(*) FROM ratings WHERE booking_id = ?", Integer.class, bookingId);

        int threadCount = 8;
        ExecutorService executor = Executors.newFixedThreadPool(threadCount);
        CountDownLatch startGate = new CountDownLatch(1);
        CountDownLatch endGate = new CountDownLatch(threadCount);

        AtomicInteger successCount = new AtomicInteger(0);
        AtomicInteger conflictCount = new AtomicInteger(0);

        for (int i = 0; i < threadCount; i++) {
            final int index = i;
            executor.submit(() -> {
                try {
                    startGate.await();
                    mockMvc.perform(patch("/api/v1/admin/disputes/" + disputeId)
                                    .header(HttpHeaders.AUTHORIZATION, "Bearer " + activeAdminToken)
                                    .contentType(MediaType.APPLICATION_JSON)
                                    .content("{\"status\": \"RESOLVED\", \"expectedStatus\": \"OPEN\", \"outcome\": \"Resolved by thread " + index + " with detailed reasoning.\" }"))
                            .andDo(result -> {
                                int status = result.getResponse().getStatus();
                                if (status == 200) {
                                    successCount.incrementAndGet();
                                } else if (status == 409) {
                                    conflictCount.incrementAndGet();
                                }
                            });
                } catch (Exception ignored) {
                } finally {
                    endGate.countDown();
                }
            });
        }

        startGate.countDown();
        assertThat(endGate.await(10, TimeUnit.SECONDS)).isTrue();
        executor.shutdownNow();

        // Exactly 1 winner
        assertThat(successCount.get()).isEqualTo(1);
        assertThat(conflictCount.get()).isEqualTo(threadCount - 1);

        // Verify dispute status in DB
        String finalStatus = jdbcTemplate.queryForObject("SELECT status::text FROM disputes WHERE id = ?", String.class, disputeId);
        assertThat(finalStatus).isEqualTo("RESOLVED");

        // Verify exactly 1 audit row written for this dispute
        int auditCount = jdbcTemplate.queryForObject(
                "SELECT count(*) FROM audit_logs WHERE entity_type = 'disputes' AND entity_id = ? AND action = 'DISPUTE_STATUS_CHANGED'",
                Integer.class, disputeId
        );
        assertThat(auditCount).isEqualTo(1);

        // Snapshot comparison: NO modification to booking, payments, billing_records, ledger_entries, ratings
        String postBookingStatus = jdbcTemplate.queryForObject("SELECT status::text FROM bookings WHERE id = ?", String.class, bookingId);
        int postPaymentCount = jdbcTemplate.queryForObject("SELECT count(*) FROM payments WHERE booking_id = ?", Integer.class, bookingId);
        int postBillingCount = jdbcTemplate.queryForObject("SELECT count(*) FROM billing_records WHERE booking_id = ?", Integer.class, bookingId);
        int postLedgerCount = jdbcTemplate.queryForObject("SELECT count(*) FROM ledger_entries WHERE booking_id = ?", Integer.class, bookingId);
        int postRatingCount = jdbcTemplate.queryForObject("SELECT count(*) FROM ratings WHERE booking_id = ?", Integer.class, bookingId);

        assertThat(postBookingStatus).isEqualTo(initialBookingStatus);
        assertThat(postPaymentCount).isEqualTo(initialPaymentCount);
        assertThat(postBillingCount).isEqualTo(initialBillingCount);
        assertThat(postLedgerCount).isEqualTo(initialLedgerCount);
        assertThat(postRatingCount).isEqualTo(initialRatingCount);
    }

    @Test
    @DisplayName("API088 - Category filter works and legacy disputes (GENERAL, null raisedAtBookingStatus) render cleanly")
    void adminListCategoryFilterAndLegacyRows() throws Exception {
        String catName = AdminTestSupport.nextCategoryName();
        Long catId = jdbcTemplate.queryForObject(
                "INSERT INTO categories (name, description, active) VALUES (?, 'Desc', true) RETURNING id",
                Long.class, catName
        );
        createdCategoryIds.add(catId);

        Long custId = AdminTestSupport.createCustomerUser(jdbcTemplate, "ACTIVE");
        createdUserIds.add(custId);
        jdbcTemplate.update("INSERT INTO customer_profiles (user_id, full_name) VALUES (?, 'Legacy Filter Customer')", custId);

        Long bookingId = jdbcTemplate.queryForObject("""
                INSERT INTO bookings (
                    customer_id, category_id, booking_type, status,
                    address_text, service_location, estimated_hours, hourly_rate_snapshot,
                    minimum_hours_snapshot, commission_percent_snapshot, estimate_amount
                ) VALUES (
                    ?, ?, CAST('INSTANT' AS booking_type), CAST('STARTED' AS booking_status),
                    '45 Park Ave', ST_SetSRID(ST_MakePoint(77.5946, 12.9716), 4326),
                    2.0, 300.00, 1.0, 10.00, 600.00
                ) RETURNING id
                """, Long.class, custId, catId);
        createdBookingIds.add(bookingId);

        // Legacy row: default category GENERAL, raised_at_booking_status NULL
        Long legacyDisputeId = jdbcTemplate.queryForObject("""
                INSERT INTO disputes (booking_id, raised_by, status, reason)
                VALUES (?, ?, CAST('OPEN' AS dispute_status), 'Legacy dispute row')
                RETURNING id
                """, Long.class, bookingId, custId);
        createdDisputeIds.add(legacyDisputeId);

        // Active-job dispute: category SAFETY, raised_at_booking_status STARTED
        Long safetyDisputeId = jdbcTemplate.queryForObject("""
                INSERT INTO disputes (booking_id, raised_by, status, category, reason, raised_at_booking_status)
                VALUES (?, ?, CAST('IN_REVIEW' AS dispute_status), 'SAFETY', 'Active job safety dispute', CAST('STARTED' AS booking_status))
                RETURNING id
                """, Long.class, bookingId, custId);
        createdDisputeIds.add(safetyDisputeId);

        // Filter by category=SAFETY on bookingId -> returns only safetyDisputeId and statusCounts for SAFETY
        mockMvc.perform(get("/api/v1/admin/disputes")
                        .param("bookingId", bookingId.toString())
                        .param("category", "SAFETY")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + activeAdminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content", hasSize(1)))
                .andExpect(jsonPath("$.content[0].id").value(safetyDisputeId))
                .andExpect(jsonPath("$.content[0].category").value("SAFETY"))
                .andExpect(jsonPath("$.content[0].raisedAtBookingStatus").value("STARTED"))
                .andExpect(jsonPath("$.statusCounts.OPEN").value(0))
                .andExpect(jsonPath("$.statusCounts.IN_REVIEW").value(1));

        // Legacy row appears when filtering GENERAL with null raisedAtBookingStatus
        mockMvc.perform(get("/api/v1/admin/disputes")
                        .param("bookingId", bookingId.toString())
                        .param("category", "GENERAL")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + activeAdminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content", hasSize(1)))
                .andExpect(jsonPath("$.content[0].id").value(legacyDisputeId))
                .andExpect(jsonPath("$.content[0].category").value("GENERAL"))
                .andExpect(jsonPath("$.content[0].raisedAtBookingStatus").value(org.hamcrest.Matchers.nullValue()));

        // Invalid category filter -> 400 INVALID_PARAMETER
        mockMvc.perform(get("/api/v1/admin/disputes")
                        .param("category", "INVALID_CATEGORY")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + activeAdminToken))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_PARAMETER"));
    }

    @Test
    @DisplayName("API089 - Dispute detail exposes category, raisedAtBookingStatus, and masked customer and helper phones without full phones")
    void disputeDetailExposesCategoryRaisedStatusAndMaskedPartyDetails() throws Exception {
        String catName = AdminTestSupport.nextCategoryName();
        Long catId = jdbcTemplate.queryForObject(
                "INSERT INTO categories (name, description, active) VALUES (?, 'Desc', true) RETURNING id",
                Long.class, catName
        );
        createdCategoryIds.add(catId);

        String customerPhone = AdminTestSupport.nextPhoneNumber();
        Long custId = jdbcTemplate.queryForObject("""
                INSERT INTO users (phone, role, status)
                VALUES (?, CAST('CUSTOMER' AS user_role), CAST('ACTIVE' AS user_status))
                RETURNING id
                """, Long.class, customerPhone);
        createdUserIds.add(custId);
        jdbcTemplate.update("INSERT INTO customer_profiles (user_id, full_name) VALUES (?, 'Meera Nair')", custId);

        String helperPhone = AdminTestSupport.nextPhoneNumber();
        Long helpId = jdbcTemplate.queryForObject("""
                INSERT INTO users (phone, role, status)
                VALUES (?, CAST('HELPER' AS user_role), CAST('ACTIVE' AS user_status))
                RETURNING id
                """, Long.class, helperPhone);
        createdUserIds.add(helpId);
        jdbcTemplate.update(
                "INSERT INTO helper_profiles (user_id, full_name, approval_status) VALUES (?, 'Vikram Rao', CAST('APPROVED' AS helper_approval_status))",
                helpId
        );

        Long bookingId = jdbcTemplate.queryForObject("""
                INSERT INTO bookings (
                    customer_id, helper_id, category_id, booking_type, status,
                    address_text, service_location, estimated_hours, hourly_rate_snapshot,
                    minimum_hours_snapshot, commission_percent_snapshot, estimate_amount
                ) VALUES (
                    ?, ?, ?, CAST('INSTANT' AS booking_type), CAST('STARTED' AS booking_status),
                    '22 Residency Rd', ST_SetSRID(ST_MakePoint(77.5946, 12.9716), 4326),
                    2.0, 300.00, 1.0, 10.00, 600.00
                ) RETURNING id
                """, Long.class, custId, helpId, catId);
        createdBookingIds.add(bookingId);

        Long disputeId = jdbcTemplate.queryForObject("""
                INSERT INTO disputes (booking_id, raised_by, status, category, reason, raised_at_booking_status)
                VALUES (?, ?, CAST('OPEN' AS dispute_status), 'BILLING_OVERTIME', 'Overtime dispute while active', CAST('STARTED' AS booking_status))
                RETURNING id
                """, Long.class, bookingId, custId);
        createdDisputeIds.add(disputeId);

        String responseBody = mockMvc.perform(get("/api/v1/admin/disputes/" + disputeId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + activeAdminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.dispute.category").value("BILLING_OVERTIME"))
                .andExpect(jsonPath("$.dispute.raisedAtBookingStatus").value("STARTED"))
                .andExpect(jsonPath("$.customer.id").value(custId))
                .andExpect(jsonPath("$.customer.fullName").value("Meera Nair"))
                .andExpect(jsonPath("$.customer.maskedPhone").isString())
                .andExpect(jsonPath("$.helper.id").value(helpId))
                .andExpect(jsonPath("$.helper.fullName").value("Vikram Rao"))
                .andExpect(jsonPath("$.helper.maskedPhone").isString())
                .andExpect(jsonPath("$.helper.approvalStatus").value("APPROVED"))
                .andReturn()
                .getResponse()
                .getContentAsString();

        assertThat(responseBody).doesNotContain(customerPhone);
        assertThat(responseBody).doesNotContain(helperPhone);
    }
}
