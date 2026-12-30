package com.dosth.backend.helpermobile;

import com.dosth.backend.dto.HelperMobileDtos.AvailabilityRequest;
import com.dosth.backend.dto.HelperMobileDtos.LocationRequest;
import com.dosth.backend.entity.KycDocumentType;
import com.dosth.backend.service.AdminDisputeService;
import com.dosth.backend.service.HelperDispatchService;
import com.dosth.backend.service.HelperJobService;
import com.dosth.backend.service.HelperMobilePresenceStore;
import com.dosth.backend.service.HelperMobileService;
import com.dosth.backend.storage.LocalKycDocumentStorage;
import com.dosth.backend.validation.KycUploadValidator;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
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
 * Verifies active-job disputes when helper.workflows.enabled=true without wrapping the
 * class in @Transactional so real database locks and cross-service transactions execute.
 */
@SpringBootTest
@AutoConfigureMockMvc
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@EnabledIfEnvironmentVariable(
        named = "DOSTH_HELPER_MOBILE_TEST_URL",
        matches = "jdbc:postgresql://127\\.0\\.0\\.1:[0-9]+/dosth_helper_mobile_test_[a-z0-9_]+"
)
class HelperActiveJobDisputeIntegrationTest {

    private static final String SCHEMA = "dispute_wf_" + UUID.randomUUID().toString().replace("-", "");

    @DynamicPropertySource
    static void isolated(DynamicPropertyRegistry registry) {
        HelperWorkflowTestMigrations.configureCurrent(registry, SCHEMA);
    }

    @Autowired private JdbcTemplate jdbc;
    @Autowired private HelperMobileService mobile;
    @Autowired private HelperDispatchService dispatch;
    @Autowired private HelperJobService jobs;
    @Autowired private HelperMobilePresenceStore presence;
    @Autowired private LocalKycDocumentStorage storage;
    @Autowired private StringRedisTemplate redis;
    @Autowired private AdminDisputeService adminDisputes;
    @Autowired private MockMvc mvc;
    @Autowired private JwtEncoder encoder;
    @Autowired private ObjectMapper objectMapper;

    @Value("${jwt.issuer}") private String issuer;
    @Value("${jwt.app-audience}") private String audience;

    private final List<Long> helpers = new ArrayList<>();
    private final List<String> files = new ArrayList<>();
    private long categoryId;
    private long customerId;

    @BeforeEach
    void fixtures() {
        categoryId = jdbc.queryForObject(
                "INSERT INTO categories(name) VALUES (?) RETURNING id",
                Long.class, "DisputeCat-" + UUID.randomUUID()
        );
        customerId = user("CUSTOMER");
        jdbc.update("INSERT INTO customer_profiles(user_id, full_name) VALUES (?, 'Workflow Customer')", customerId);
    }

    @AfterEach
    void cleanup() {
        for (long h : helpers) {
            presence.offline(h);
        }
        helpers.clear();
        for (String f : files) {
            storage.delete(f);
        }
        files.clear();
        var keys = redis.keys("dosth:helper-mobile:test:" + SCHEMA + ":job-otp:*");
        if (keys != null && !keys.isEmpty()) {
            redis.delete(keys);
        }
    }

    @Test
    void customerAndHelperCanRaiseDisputeOnStartedBookingWithoutBlockingCompletionOrPayment() throws Exception {
        long helperId = approvedHelper(20, 85);
        long bookingId = startedBooking(helperId);

        String customerToken = token(customerId, "CUSTOMER");
        String helperToken = token(helperId, "HELPER");

        // Customer files SAFETY dispute on STARTED booking (ended_at is NULL)
        MvcResult customerCreate = mvc.perform(post("/api/v1/bookings/{id}/disputes", bookingId)
                        .header("Authorization", "Bearer " + customerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"description\":\"Customer safety concern during active work\",\"category\":\"SAFETY\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").isNumber())
                .andReturn();
        long customerDisputeId = objectMapper.readTree(customerCreate.getResponse().getContentAsString()).path("id").asLong();

        // Helper files BEHAVIOR dispute on the SAME STARTED booking (no endedAt required!)
        MvcResult helperCreate = mvc.perform(post("/api/v1/bookings/{id}/disputes", bookingId)
                        .header("Authorization", "Bearer " + helperToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"description\":\"Helper reported customer issue during active work\",\"category\":\"BEHAVIOR\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").isNumber())
                .andReturn();
        long helperDisputeId = objectMapper.readTree(helperCreate.getResponse().getContentAsString()).path("id").asLong();

        assertThat(helperDisputeId).isNotEqualTo(customerDisputeId);

        // Booking remains STARTED; dispute rows captured raised_at_booking_status=STARTED
        assertThat(jdbc.queryForObject("SELECT status::text FROM bookings WHERE id = ?", String.class, bookingId))
                .isEqualTo("STARTED");
        assertThat(jdbc.queryForObject("SELECT raised_at_booking_status::text FROM disputes WHERE id = ?", String.class, customerDisputeId))
                .isEqualTo("STARTED");
        assertThat(jdbc.queryForObject("SELECT raised_at_booking_status::text FROM disputes WHERE id = ?", String.class, helperDisputeId))
                .isEqualTo("STARTED");

        // GET /bookings/{id}/disputes isolates per caller and hides resolution until closed
        mvc.perform(get("/api/v1/bookings/{id}/disputes", bookingId)
                        .header("Authorization", "Bearer " + customerToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", hasSize(1)))
                .andExpect(jsonPath("$[0].id").value(customerDisputeId))
                .andExpect(jsonPath("$[0].category").value("SAFETY"))
                .andExpect(jsonPath("$[0].raisedAtBookingStatus").value("STARTED"))
                .andExpect(jsonPath("$[0].resolution").value(nullValue()));

        mvc.perform(get("/api/v1/bookings/{id}/disputes", bookingId)
                        .header("Authorization", "Bearer " + helperToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", hasSize(1)))
                .andExpect(jsonPath("$[0].id").value(helperDisputeId))
                .andExpect(jsonPath("$[0].category").value("BEHAVIOR"))
                .andExpect(jsonPath("$[0].raisedAtBookingStatus").value("STARTED"))
                .andExpect(jsonPath("$[0].resolution").value(nullValue()));

        // With OPEN disputes still active, helper completes job (STARTED -> COMPLETED) and customer creates payment order!
        mvc.perform(post("/api/v1/bookings/{id}/complete", bookingId)
                        .header("Authorization", "Bearer " + helperToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("COMPLETED"));

        mvc.perform(post("/api/v1/payments/order")
                        .header("Authorization", "Bearer " + customerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"bookingId\":" + bookingId + "}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.bookingId").value(bookingId))
                .andExpect(jsonPath("$.paymentId").isNumber())
                .andExpect(jsonPath("$.orderId").isString());
    }

    @Test
    void rejectsIneligibleStatusesWithBookingConflictRejectsActiveDuplicateAndAllowsRefilingAfterClose() throws Exception {
        long helperId = approvedHelper(20, 85);
        long startedBookingId = startedBooking(helperId);
        String customerToken = token(customerId, "CUSTOMER");
        String helperToken = token(helperId, "HELPER");

        // Invalid category -> 400 VALIDATION_ERROR with fieldErrors for category
        mvc.perform(post("/api/v1/bookings/{id}/disputes", startedBookingId)
                        .header("Authorization", "Bearer " + helperToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"description\":\"Bad category\",\"category\":\"NOT_VALID\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"))
                .andExpect(jsonPath("$.fieldErrors[0].field").value("category"));

        // Raise helper dispute on STARTED booking, reject duplicate active with DISPUTE_EXISTS
        long firstId = objectMapper.readTree(
                mvc.perform(post("/api/v1/bookings/{id}/disputes", startedBookingId)
                                .header("Authorization", "Bearer " + helperToken)
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("{\"description\":\"First helper report\"}"))
                        .andExpect(status().isOk())
                        .andReturn().getResponse().getContentAsString()
        ).path("id").asLong();

        mvc.perform(post("/api/v1/bookings/{id}/disputes", startedBookingId)
                        .header("Authorization", "Bearer " + helperToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"description\":\"Duplicate helper report\"}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("DISPUTE_EXISTS"));

        // Admin moves to RESOLVED -> helper can re-file; GET exposes resolution only for RESOLVED
        Long adminId = user("ADMIN");
        adminDisputes.updateDispute(adminId, firstId, new com.dosth.backend.dto.AdminUpdateDisputeRequest(
                "RESOLVED", "Confirmed with both parties during job.", null, "OPEN"
        ));
        mvc.perform(get("/api/v1/bookings/{id}/disputes", startedBookingId)
                        .header("Authorization", "Bearer " + helperToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].resolution").value("Confirmed with both parties during job."));

        mvc.perform(post("/api/v1/bookings/{id}/disputes", startedBookingId)
                        .header("Authorization", "Bearer " + helperToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"description\":\"New dispute after resolve\",\"category\":\"DAMAGE\"}"))
                .andExpect(status().isOk());

        // Complete startedBookingId so helper's booking reservation is released before dispatching assignedId.
        jobs.complete(auth(helperId, "HELPER"), startedBookingId);

        // SEARCHING, ASSIGNED, EN_ROUTE, NO_HELPER -> 409 BOOKING_CONFLICT ("Booking is no longer in the required state")
        long searchingId = booking(null);
        mvc.perform(post("/api/v1/bookings/{id}/disputes", searchingId)
                        .header("Authorization", "Bearer " + customerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"description\":\"Searching booking dispute\"}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("BOOKING_CONFLICT"));

        long assignedId = booking(null);
        dispatch.dispatch(assignedId);
        dispatch.accept(auth(helperId, "HELPER"), assignedId);
        mvc.perform(post("/api/v1/bookings/{id}/disputes", assignedId)
                        .header("Authorization", "Bearer " + helperToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"description\":\"Assigned booking dispute\"}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("BOOKING_CONFLICT"));

        jobs.enRoute(auth(helperId, "HELPER"), assignedId);
        mvc.perform(post("/api/v1/bookings/{id}/disputes", assignedId)
                        .header("Authorization", "Bearer " + helperToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"description\":\"En route booking dispute\"}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("BOOKING_CONFLICT"));

        long noHelperId = booking(null);
        jdbc.update("UPDATE bookings SET status = 'NO_HELPER'::booking_status WHERE id = ?", noHelperId);
        mvc.perform(post("/api/v1/bookings/{id}/disputes", noHelperId)
                        .header("Authorization", "Bearer " + customerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"description\":\"No helper booking dispute\"}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("BOOKING_CONFLICT"));

        // CANCELLED customer dispute is allowed even when helper_id IS NULL
        long cancelledId = booking(null);
        jdbc.update("UPDATE bookings SET status = 'CANCELLED'::booking_status WHERE id = ?", cancelledId);
        mvc.perform(post("/api/v1/bookings/{id}/disputes", cancelledId)
                        .header("Authorization", "Bearer " + customerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"description\":\"Cancelled booking customer dispute\",\"category\":\"OTHER\"}"))
                .andExpect(status().isOk());
    }

    @Test
    void parallelHelperDisputeCreatesProduceExactlyOneRowWithoutDeadlock() throws Exception {
        long helperId = approvedHelper(20, 85);
        long bookingId = startedBooking(helperId);
        String helperToken = token(helperId, "HELPER");

        int threads = 6;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch go = new CountDownLatch(1);
        CountDownLatch done = new CountDownLatch(threads);
        AtomicInteger succeeded = new AtomicInteger();
        AtomicInteger conflicted = new AtomicInteger();
        AtomicInteger unexpected = new AtomicInteger();

        try {
            for (int i = 0; i < threads; i++) {
                final int idx = i;
                pool.submit(() -> {
                    ready.countDown();
                    try {
                        go.await();
                        MvcResult res = mvc.perform(post("/api/v1/bookings/{id}/disputes", bookingId)
                                        .header("Authorization", "Bearer " + helperToken)
                                        .contentType(MediaType.APPLICATION_JSON)
                                        .content("{\"description\":\"Concurrent helper report " + idx + "\",\"category\":\"SAFETY\"}"))
                                .andReturn();
                        int st = res.getResponse().getStatus();
                        if (st == 200) {
                            succeeded.incrementAndGet();
                        } else if (st == 409) {
                            conflicted.incrementAndGet();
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
        assertThat(succeeded.get()).isEqualTo(1);
        assertThat(conflicted.get()).isEqualTo(threads - 1);
        assertThat(jdbc.queryForObject(
                "SELECT count(*) FROM disputes WHERE booking_id = ? AND raised_by = ?",
                Integer.class, bookingId, helperId)).isEqualTo(1);
    }

    private long startedBooking(long helperId) {
        long bookingId = booking(null);
        dispatch.dispatch(bookingId);
        dispatch.accept(auth(helperId, "HELPER"), bookingId);
        jobs.enRoute(auth(helperId, "HELPER"), bookingId);
        jobs.arrived(auth(helperId, "HELPER"), bookingId);
        var otp = jobs.issueStartOtp(auth(customerId, "CUSTOMER"), bookingId);
        jobs.start(auth(helperId, "HELPER"), bookingId, otp.code());
        return bookingId;
    }

    private long booking(Instant scheduled) {
        return jdbc.queryForObject("""
                INSERT INTO bookings(customer_id, category_id, booking_type, address_text, service_location, scheduled_at,
                    estimated_hours, hourly_rate_snapshot, minimum_hours_snapshot, commission_percent_snapshot, estimate_amount)
                VALUES (?, ?, ?::booking_type, 'Synthetic address', ST_SetSRID(ST_MakePoint(85, 20), 4326)::geography,
                    ?, 2, 300, 1, 10, 600) RETURNING id
                """, Long.class, customerId, categoryId, scheduled == null ? "INSTANT" : "SCHEDULED", scheduled);
    }

    private long approvedHelper(double lat, double lon) {
        long id = user("HELPER");
        helpers.add(id);
        jdbc.update("INSERT INTO helper_profiles(user_id, full_name, approval_status) VALUES (?, 'Workflow Helper', 'APPROVED')", id);
        jdbc.update("INSERT INTO helper_categories(helper_id, category_id) VALUES (?, ?)", id, categoryId);
        jdbc.update("INSERT INTO helper_kyc_applications(helper_id, status) VALUES (?, 'APPROVED')", id);
        try {
            var bytes = new ByteArrayOutputStream();
            ImageIO.write(new BufferedImage(1, 1, BufferedImage.TYPE_INT_RGB), "png", bytes);
            for (var type : KycDocumentType.values()) {
                String key = storage.newKey(id, type, "png");
                files.add(key);
                storage.write(key, bytes.toByteArray());
                jdbc.update("""
                        INSERT INTO kyc_documents(helper_id, document_type, object_key, status, original_filename,
                            media_type, size_bytes, sha256, uploaded_at, revision, is_current)
                        VALUES (?, ?, ?, 'APPROVED', 'synthetic.png', 'image/png', ?, ?, now(), 1, true)
                        """, id, type.name(), key, bytes.size(), KycUploadValidator.hash(bytes.toByteArray()));
            }
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
        mobile.setAvailability(auth(id, "HELPER"), new AvailabilityRequest(true));
        mobile.updateLocation(auth(id, "HELPER"), new LocationRequest(lat, lon, 5d, Instant.now()));
        return id;
    }

    private long user(String role) {
        return jdbc.queryForObject(
                "INSERT INTO users(phone, role) VALUES (?, ?::user_role) RETURNING id",
                Long.class, "wf-" + UUID.randomUUID().toString().substring(0, 16), role
        );
    }

    private JwtAuthenticationToken auth(long id, String role) {
        return new JwtAuthenticationToken(
                Jwt.withTokenValue("synthetic").header("alg", "HS256").subject(Long.toString(id))
                        .expiresAt(Instant.now().plusSeconds(600)).build(),
                List.of(new SimpleGrantedAuthority("ROLE_" + role))
        );
    }

    private String token(long id, String role) {
        return encoder.encode(JwtEncoderParameters.from(
                JwsHeader.with(MacAlgorithm.HS256).build(),
                JwtClaimsSet.builder()
                        .issuer(issuer)
                        .audience(List.of(audience))
                        .subject(Long.toString(id))
                        .issuedAt(Instant.now())
                        .expiresAt(Instant.now().plusSeconds(600))
                        .claim("token_type", "access")
                        .claim("roles", List.of(role))
                        .build()
        )).getTokenValue();
    }
}
