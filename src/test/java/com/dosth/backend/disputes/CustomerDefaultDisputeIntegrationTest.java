package com.dosth.backend.disputes;

import com.dosth.backend.admin.AdminTestSupport;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.nullValue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Verifies customer & participant dispute flows with default helper.workflows.enabled=false
 * without wrapping the test class in @Transactional so real locks and transactions are exercised.
 */
@SpringBootTest
@AutoConfigureMockMvc
class CustomerDefaultDisputeIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private JwtEncoder jwtEncoder;

    @Value("${jwt.issuer:dosth-backend}")
    private String issuer;

    @Value("${jwt.app-audience:dosth-app}")
    private String appAudience;

    @Value("${jwt.audience:dosth-admin}")
    private String adminAudience;

    private final List<Long> bookingIds = new ArrayList<>();
    private final List<Long> categoryIds = new ArrayList<>();
    private final List<Long> userIds = new ArrayList<>();

    private Long categoryId;
    private Long customerId;
    private Long helperId;
    private String customerToken;
    private String helperToken;

    @BeforeEach
    void setUp() {
        String catName = AdminTestSupport.nextCategoryName();
        categoryId = jdbcTemplate.queryForObject(
                "INSERT INTO categories (name, description, active) VALUES (?, 'Desc', true) RETURNING id",
                Long.class, catName
        );
        categoryIds.add(categoryId);

        customerId = AdminTestSupport.createCustomerUser(jdbcTemplate, "ACTIVE");
        userIds.add(customerId);
        jdbcTemplate.update("INSERT INTO customer_profiles (user_id, full_name) VALUES (?, 'Dispute Customer')", customerId);

        helperId = AdminTestSupport.createHelperUser(jdbcTemplate, "APPROVED");
        userIds.add(helperId);

        customerToken = AdminTestSupport.generateToken(jwtEncoder, issuer, appAudience, customerId, "CUSTOMER");
        helperToken = AdminTestSupport.generateToken(jwtEncoder, issuer, appAudience, helperId, "HELPER");
    }

    @AfterEach
    void tearDown() {
        for (Long bid : bookingIds) {
            jdbcTemplate.update("DELETE FROM disputes WHERE booking_id = ?", bid);
            jdbcTemplate.update("DELETE FROM booking_events WHERE booking_id = ?", bid);
            jdbcTemplate.update("DELETE FROM job_sessions WHERE booking_id = ?", bid);
            jdbcTemplate.update("DELETE FROM bookings WHERE id = ?", bid);
        }
        bookingIds.clear();

        for (Long cid : categoryIds) {
            jdbcTemplate.update("DELETE FROM categories WHERE id = ?", cid);
        }
        categoryIds.clear();

        for (Long uid : userIds) {
            jdbcTemplate.update("DELETE FROM audit_logs WHERE actor_user_id = ?", uid);
            jdbcTemplate.update("DELETE FROM helper_profiles WHERE user_id = ?", uid);
            jdbcTemplate.update("DELETE FROM customer_profiles WHERE user_id = ?", uid);
            jdbcTemplate.update("DELETE FROM admin_credentials WHERE user_id = ?", uid);
            jdbcTemplate.update("DELETE FROM users WHERE id = ?", uid);
        }
        userIds.clear();
    }

    private Long createBooking(String status, Long assignedHelperId) {
        Long id = jdbcTemplate.queryForObject("""
                INSERT INTO bookings (
                    customer_id, helper_id, category_id, booking_type, status,
                    address_text, service_location, estimated_hours, hourly_rate_snapshot,
                    minimum_hours_snapshot, commission_percent_snapshot, estimate_amount
                ) VALUES (
                    ?, ?, ?, 'INSTANT'::booking_type, CAST(? AS booking_status),
                    '100 Test St', ST_SetSRID(ST_MakePoint(77.5946, 12.9716), 4326),
                    2.0, 300.00, 1.0, 10.00, 600.00
                ) RETURNING id
                """, Long.class, customerId, assignedHelperId, categoryId, status);
        bookingIds.add(id);
        return id;
    }

    @Test
    void customerCanRaiseDisputeOnStartedBookingAndEventIsRecordedWhileIneligibleStatusesAreRejected() throws Exception {
        Long startedId = createBooking("STARTED", helperId);

        // Customer creates dispute on STARTED booking with category SAFETY
        mockMvc.perform(post("/api/v1/bookings/{id}/disputes", startedId)
                        .header("Authorization", "Bearer " + customerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"description\":\"Helper damaged appliance while working\",\"category\":\"SAFETY\"}"))
                .andExpect(status().isCreated());

        // bookings.status remains STARTED; dispute stores category, raised_at_booking_status, updated_at; booking_events gets dispute.created
        String bookingStatus = jdbcTemplate.queryForObject("SELECT status::text FROM bookings WHERE id = ?", String.class, startedId);
        assertThat(bookingStatus).isEqualTo("STARTED");

        var stored = jdbcTemplate.queryForMap(
                "SELECT category, raised_at_booking_status::text AS raised_status, updated_at FROM disputes WHERE booking_id = ? AND raised_by = ?",
                startedId, customerId
        );
        assertThat(stored.get("category")).isEqualTo("SAFETY");
        assertThat(stored.get("raised_status")).isEqualTo("STARTED");
        assertThat(stored.get("updated_at")).isNotNull();

        Integer eventCount = jdbcTemplate.queryForObject(
                "SELECT count(*) FROM booking_events WHERE booking_id = ? AND actor_user_id = ? AND event_type = 'dispute.created'",
                Integer.class, startedId, customerId
        );
        assertThat(eventCount).isEqualTo(1);

        // Unknown category -> 400 VALIDATION_ERROR with fieldErrors for category
        mockMvc.perform(post("/api/v1/bookings/{id}/disputes", startedId)
                        .header("Authorization", "Bearer " + customerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"description\":\"Invalid category test\",\"category\":\"BOGUS_TYPE\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"))
                .andExpect(jsonPath("$.fieldErrors[0].field").value("category"));

        // Omitted category defaults to GENERAL (on another STARTED booking)
        Long startedDefaultCat = createBooking("STARTED", helperId);
        mockMvc.perform(post("/api/v1/bookings/{id}/disputes", startedDefaultCat)
                        .header("Authorization", "Bearer " + customerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"description\":\"Default category report\"}"))
                .andExpect(status().isCreated());
        assertThat(jdbcTemplate.queryForObject(
                "SELECT category FROM disputes WHERE booking_id = ? AND raised_by = ?",
                String.class, startedDefaultCat, customerId)).isEqualTo("GENERAL");

        // Rejected statuses preserve DISPUTE_NOT_ELIGIBLE
        for (String ineligible : List.of("SEARCHING", "ASSIGNED", "EN_ROUTE", "NO_HELPER")) {
            Long hId = "SEARCHING".equals(ineligible) || "NO_HELPER".equals(ineligible) ? null : helperId;
            Long bId = createBooking(ineligible, hId);
            mockMvc.perform(post("/api/v1/bookings/{id}/disputes", bId)
                            .header("Authorization", "Bearer " + customerToken)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"description\":\"Early report attempt\"}"))
                    .andExpect(status().isConflict())
                    .andExpect(jsonPath("$.code").value("DISPUTE_NOT_ELIGIBLE"));
        }

        // Eligible post-start/terminal statuses succeed
        for (String eligible : List.of("COMPLETED", "PAID", "DISPUTED", "CANCELLED")) {
            Long bId = createBooking(eligible, helperId);
            mockMvc.perform(post("/api/v1/bookings/{id}/disputes", bId)
                            .header("Authorization", "Bearer " + customerToken)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"description\":\"Report for status " + eligible + "\"}"))
                    .andExpect(status().isCreated());
        }

        // Unchanged SecurityConfig behavior for other roles: helper POST under helper.workflows.enabled=false -> 403
        mockMvc.perform(post("/api/v1/bookings/{id}/disputes", startedId)
                        .header("Authorization", "Bearer " + helperToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"description\":\"Helper POST when workflows disabled\"}"))
                .andExpect(status().isForbidden());
    }

    @Test
    void secondActiveDisputeRejectedWithDisputeExistsWhileOtherPartyAndClosedRefilingWork() throws Exception {
        Long bookingId = createBooking("STARTED", helperId);

        // Pre-existing OPEN dispute by helper must NOT block customer!
        jdbcTemplate.update("""
                INSERT INTO disputes (booking_id, raised_by, status, category, reason, raised_at_booking_status)
                VALUES (?, ?, 'OPEN'::dispute_status, 'BEHAVIOR', 'Helper raised earlier issue', 'STARTED'::booking_status)
                """, bookingId, helperId);

        // Customer can still raise first dispute
        mockMvc.perform(post("/api/v1/bookings/{id}/disputes", bookingId)
                        .header("Authorization", "Bearer " + customerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"description\":\"Customer dispute after helper dispute\",\"category\":\"SERVICE_QUALITY\"}"))
                .andExpect(status().isCreated());

        // Second OPEN dispute by same customer -> 409 DISPUTE_EXISTS
        mockMvc.perform(post("/api/v1/bookings/{id}/disputes", bookingId)
                        .header("Authorization", "Bearer " + customerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"description\":\"Duplicate OPEN attempt\"}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("DISPUTE_EXISTS"));

        // Move customer dispute to IN_REVIEW -> still blocked with 409 DISPUTE_EXISTS
        jdbcTemplate.update(
                "UPDATE disputes SET status = 'IN_REVIEW'::dispute_status WHERE booking_id = ? AND raised_by = ?",
                bookingId, customerId
        );
        mockMvc.perform(post("/api/v1/bookings/{id}/disputes", bookingId)
                        .header("Authorization", "Bearer " + customerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"description\":\"Duplicate IN_REVIEW attempt\"}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("DISPUTE_EXISTS"));

        // Close as RESOLVED -> re-filing succeeds
        jdbcTemplate.update(
                "UPDATE disputes SET status = 'RESOLVED'::dispute_status, resolution = 'Resolved by admin team', resolved_at = now() WHERE booking_id = ? AND raised_by = ?",
                bookingId, customerId
        );
        mockMvc.perform(post("/api/v1/bookings/{id}/disputes", bookingId)
                        .header("Authorization", "Bearer " + customerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"description\":\"Follow-up dispute after resolved\",\"category\":\"DAMAGE\"}"))
                .andExpect(status().isCreated());

        // Close as REJECTED -> re-filing again succeeds
        jdbcTemplate.update(
                "UPDATE disputes SET status = 'REJECTED'::dispute_status, resolution = 'Rejected by admin team', resolved_at = now() WHERE booking_id = ? AND raised_by = ? AND status = 'OPEN'::dispute_status",
                bookingId, customerId
        );
        mockMvc.perform(post("/api/v1/bookings/{id}/disputes", bookingId)
                        .header("Authorization", "Bearer " + customerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"description\":\"Re-filed after rejection\",\"category\":\"OTHER\"}"))
                .andExpect(status().isCreated());
    }

    @Test
    void parallelDisputeCreatesBySameCustomerProduceExactlyOneRowWithoutDeadlock() throws Exception {
        Long bookingId = createBooking("STARTED", helperId);
        int threads = 6;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch go = new CountDownLatch(1);
        CountDownLatch done = new CountDownLatch(threads);
        AtomicInteger created = new AtomicInteger();
        AtomicInteger existsConflict = new AtomicInteger();
        AtomicInteger unexpected = new AtomicInteger();

        try {
            for (int i = 0; i < threads; i++) {
                final int idx = i;
                pool.submit(() -> {
                    ready.countDown();
                    try {
                        go.await();
                        MvcResult res = mockMvc.perform(post("/api/v1/bookings/{id}/disputes", bookingId)
                                        .header("Authorization", "Bearer " + customerToken)
                                        .contentType(MediaType.APPLICATION_JSON)
                                        .content("{\"description\":\"Concurrent customer report " + idx + "\"}"))
                                .andReturn();
                        int st = res.getResponse().getStatus();
                        if (st == 201) {
                            created.incrementAndGet();
                        } else if (st == 409) {
                            existsConflict.incrementAndGet();
                        } else {
                            unexpected.incrementAndGet();
                        }
                    } catch (Exception e) {
                        unexpected.incrementAndGet();
                    } finally {
                        done.countDown();
                    }
                });
            }
            assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
            go.countDown();
            assertThat(done.await(15, TimeUnit.SECONDS)).isTrue();
        } finally {
            pool.shutdownNow();
        }

        assertThat(unexpected.get()).isZero();
        assertThat(created.get()).isEqualTo(1);
        assertThat(existsConflict.get()).isEqualTo(threads - 1);
        assertThat(jdbcTemplate.queryForObject(
                "SELECT count(*) FROM disputes WHERE booking_id = ? AND raised_by = ?",
                Integer.class, bookingId, customerId)).isEqualTo(1);
    }

    @Test
    void getBookingDisputesReturnsCallerOwnDisputesOnlyWithConditionalResolutionAndParticipantAuth() throws Exception {
        Long bookingId = createBooking("STARTED", helperId);
        Long otherCustomerId = AdminTestSupport.createCustomerUser(jdbcTemplate, "ACTIVE");
        userIds.add(otherCustomerId);
        Long adminId = AdminTestSupport.createAdminUser(jdbcTemplate, AdminTestSupport.nextUsername(), "ACTIVE");
        userIds.add(adminId);

        String otherCustomerToken = AdminTestSupport.generateToken(jwtEncoder, issuer, appAudience, otherCustomerId, "CUSTOMER");
        String adminToken = AdminTestSupport.generateToken(jwtEncoder, issuer, adminAudience, adminId, "ADMIN");

        // Customer has one OPEN dispute (even if resolution column had stray data, must stay null) and one RESOLVED dispute
        jdbcTemplate.update("""
                INSERT INTO disputes (booking_id, raised_by, status, category, reason, resolution, raised_at_booking_status, created_at)
                VALUES (?, ?, 'OPEN'::dispute_status, 'SAFETY', 'Open customer issue', 'Hidden draft note', 'STARTED'::booking_status, now() - interval '1 minute')
                """, bookingId, customerId);
        jdbcTemplate.update("""
                INSERT INTO disputes (booking_id, raised_by, status, category, reason, resolution, resolved_at, raised_at_booking_status, created_at)
                VALUES (?, ?, 'RESOLVED'::dispute_status, 'BILLING_OVERTIME', 'Closed customer issue', 'Verified bill with customer.', now(), 'STARTED'::booking_status, now())
                """, bookingId, customerId);

        // Helper has one REJECTED dispute
        jdbcTemplate.update("""
                INSERT INTO disputes (booking_id, raised_by, status, category, reason, resolution, resolved_at, raised_at_booking_status, created_at)
                VALUES (?, ?, 'REJECTED'::dispute_status, 'BEHAVIOR', 'Helper report', 'Insufficient evidence.', now(), 'STARTED'::booking_status, now())
                """, bookingId, helperId);

        // Customer gets only 2 customer disputes (sorted newest first), OPEN hides resolution, RESOLVED shows resolution
        mockMvc.perform(get("/api/v1/bookings/{id}/disputes", bookingId)
                        .header("Authorization", "Bearer " + customerToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", hasSize(2)))
                .andExpect(jsonPath("$[0].status").value("RESOLVED"))
                .andExpect(jsonPath("$[0].category").value("BILLING_OVERTIME"))
                .andExpect(jsonPath("$[0].description").value("Closed customer issue"))
                .andExpect(jsonPath("$[0].resolution").value("Verified bill with customer."))
                .andExpect(jsonPath("$[0].resolvedAt").isString())
                .andExpect(jsonPath("$[0].createdAt").isString())
                .andExpect(jsonPath("$[0].raisedAtBookingStatus").value("STARTED"))
                .andExpect(jsonPath("$[1].status").value("OPEN"))
                .andExpect(jsonPath("$[1].resolution").value(nullValue()))
                .andExpect(jsonPath("$[1].resolvedAt").value(nullValue()));

        // Assigned helper gets only 1 helper dispute even though helper.workflows.enabled=false
        mockMvc.perform(get("/api/v1/bookings/{id}/disputes", bookingId)
                        .header("Authorization", "Bearer " + helperToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", hasSize(1)))
                .andExpect(jsonPath("$[0].status").value("REJECTED"))
                .andExpect(jsonPath("$[0].category").value("BEHAVIOR"))
                .andExpect(jsonPath("$[0].description").value("Helper report"))
                .andExpect(jsonPath("$[0].resolution").value("Insufficient evidence."))
                .andExpect(jsonPath("$[0].raisedAtBookingStatus").value("STARTED"));

        // Non-participant -> 403, Admin -> 403, Unauthenticated -> 401, Unknown booking -> 404
        mockMvc.perform(get("/api/v1/bookings/{id}/disputes", bookingId)
                        .header("Authorization", "Bearer " + otherCustomerToken))
                .andExpect(status().isForbidden());
        mockMvc.perform(get("/api/v1/bookings/{id}/disputes", bookingId)
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isForbidden());
        mockMvc.perform(get("/api/v1/bookings/{id}/disputes", bookingId))
                .andExpect(status().isUnauthorized());
        mockMvc.perform(get("/api/v1/bookings/{id}/disputes", 99999999L)
                        .header("Authorization", "Bearer " + customerToken))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("BOOKING_NOT_FOUND"));
    }
}
