package com.dosth.backend.helpermobile;

import com.dosth.backend.dto.HelperMobileDtos.AvailabilityRequest;
import com.dosth.backend.dto.HelperMobileDtos.LocationRequest;
import com.dosth.backend.entity.KycDocumentType;
import com.dosth.backend.service.HelperDispatchService;
import com.dosth.backend.service.HelperMobilePresenceStore;
import com.dosth.backend.service.HelperMobileService;
import com.dosth.backend.service.HelperNearbyService;
import com.dosth.backend.storage.LocalKycDocumentStorage;
import com.dosth.backend.validation.KycUploadValidator;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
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
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Verifies category-edit effects on pending offers, acceptance_rate, active bookings,
 * nearby matching, dispatch, and concurrent PUT/accept operations under helper.workflows.enabled=true.
 */
@SpringBootTest
@AutoConfigureMockMvc
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@EnabledIfEnvironmentVariable(
        named = "DOSTH_HELPER_MOBILE_TEST_URL",
        matches = "jdbc:postgresql://127\\.0\\.0\\.1:[0-9]+/dosth_helper_mobile_test_[a-z0-9_]+"
)
class HelperWorkflowCategoriesIntegrationTest {

    private static final String SCHEMA = "cat_wf_" + UUID.randomUUID().toString().replace("-", "");

    @DynamicPropertySource
    static void isolated(DynamicPropertyRegistry registry) {
        HelperWorkflowTestMigrations.configureCurrent(registry, SCHEMA);
    }

    @Autowired private JdbcTemplate jdbc;
    @Autowired private HelperMobileService mobile;
    @Autowired private HelperNearbyService nearby;
    @Autowired private HelperDispatchService dispatch;
    @Autowired private HelperMobilePresenceStore presence;
    @Autowired private LocalKycDocumentStorage storage;
    @Autowired private StringRedisTemplate redis;
    @Autowired private MockMvc mvc;
    @Autowired private JwtEncoder encoder;

    @Value("${jwt.issuer}") private String issuer;
    @Value("${jwt.app-audience}") private String audience;

    private final List<Long> helpers = new ArrayList<>();
    private final List<String> files = new ArrayList<>();
    private long customerId;

    @BeforeEach
    void fixtures() {
        customerId = user("CUSTOMER");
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
    void removingCategoryWithdrawsOnlyPendingOffersForRemovedCategoryAndPreservesActiveBookingsAndAcceptanceRate() throws Exception {
        long catA = category("CatA-" + UUID.randomUUID());
        long catB = category("CatB-" + UUID.randomUUID());
        long helperId = approvedHelper(catA, 20.0, 85.0);
        jdbc.update("INSERT INTO helper_categories(helper_id, category_id) VALUES (?, ?)", helperId, catB);

        // Pre-seed acceptance_rate = 100.00 (one past ACCEPTED offer on catA)
        long pastAcceptedBooking = booking(catA, "PAID", helperId);
        long pastAttempt = attempt(pastAcceptedBooking, "ASSIGNED");
        jdbc.update("""
                INSERT INTO helper_job_offers(attempt_id, booking_id, helper_id, status, expires_at, responded_at)
                VALUES (?, ?, ?, 'ACCEPTED', now() + interval '1 minute', now())
                """, pastAttempt, pastAcceptedBooking, helperId);
        jdbc.update("UPDATE helper_profiles SET acceptance_rate = 100.00 WHERE user_id = ?", helperId);

        // 1. PENDING offer in catA -> must be withdrawn when catA is removed
        long pendingBookingA = booking(catA, "SEARCHING", null);
        long attemptA = attempt(pendingBookingA, "OPEN");
        long offerA = jdbc.queryForObject("""
                INSERT INTO helper_job_offers(attempt_id, booking_id, helper_id, status, expires_at)
                VALUES (?, ?, ?, 'PENDING', now() + interval '5 minutes') RETURNING id
                """, Long.class, attemptA, pendingBookingA, helperId);

        // 2. PENDING offer in catB -> must stay PENDING
        long pendingBookingB = booking(catB, "SEARCHING", null);
        long attemptB = attempt(pendingBookingB, "OPEN");
        long offerB = jdbc.queryForObject("""
                INSERT INTO helper_job_offers(attempt_id, booking_id, helper_id, status, expires_at)
                VALUES (?, ?, ?, 'PENDING', now() + interval '5 minutes') RETURNING id
                """, Long.class, attemptB, pendingBookingB, helperId);

        // 3. ASSIGNED booking in catA with reservation -> must stay ASSIGNED and reservation unreleased
        long assignedBookingA = booking(catA, "ASSIGNED", helperId);
        Instant now = Instant.now();
        jdbc.update("INSERT INTO helper_booking_reservations(booking_id, helper_id, occupied_start, occupied_end, released_at) VALUES (?, ?, ?, ?, NULL)",
                assignedBookingA, helperId, at(now.plusSeconds(3600)), at(now.plusSeconds(7200)));

        // 4. STARTED booking in catA -> must stay STARTED
        long startedBookingA = booking(catA, "STARTED", helperId);
        jdbc.update("INSERT INTO helper_booking_reservations(booking_id, helper_id, occupied_start, occupied_end, released_at) VALUES (?, ?, ?, ?, NULL)",
                startedBookingA, helperId, at(now), at(now.plusSeconds(1800)));

        mvc.perform(put("/api/v1/helpers/me/categories")
                        .header("Authorization", "Bearer " + token(helperId, "HELPER"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"category_ids\":[" + catB + "]}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.categories[0].id").value(catB));

        // Verify offerA WITHDRAWN with responded_at, offerB still PENDING
        var rowA = jdbc.queryForMap("SELECT status, responded_at FROM helper_job_offers WHERE id = ?", offerA);
        assertThat(rowA.get("status")).isEqualTo("WITHDRAWN");
        assertThat(rowA.get("responded_at")).isNotNull();

        assertThat(jdbc.queryForObject("SELECT status FROM helper_job_offers WHERE id = ?", String.class, offerB))
                .isEqualTo("PENDING");

        // Verify ASSIGNED & STARTED bookings and reservations untouched
        assertThat(jdbc.queryForObject("SELECT status::text FROM bookings WHERE id = ?", String.class, assignedBookingA))
                .isEqualTo("ASSIGNED");
        assertThat(jdbc.queryForObject("SELECT status::text FROM bookings WHERE id = ?", String.class, startedBookingA))
                .isEqualTo("STARTED");
        assertThat(jdbc.queryForObject("SELECT released_at FROM helper_booking_reservations WHERE booking_id = ?", Object.class, assignedBookingA))
                .isNull();

        // Acceptance rate unchanged (WITHDRAWN is excluded) and audit records withdrawnOffers=1
        assertThat(jdbc.queryForObject("SELECT acceptance_rate FROM helper_profiles WHERE user_id = ?", java.math.BigDecimal.class, helperId))
                .isEqualByComparingTo("100.00");
        assertThat(jdbc.queryForObject(
                "SELECT (metadata->>'withdrawnOffers')::int FROM audit_logs WHERE actor_user_id = ? AND action = 'HELPER_SELF_CATEGORIES_UPDATED'",
                Integer.class, helperId)).isEqualTo(1);
    }

    @Test
    void addingCategoryImmediatelyEnablesMatchingAndDispatchAndRemovingExcludesHelper() throws Exception {
        long catA = category("MatchA-" + UUID.randomUUID());
        long catB = category("MatchB-" + UUID.randomUUID());
        long helperId = approvedHelper(catA, 20.0, 85.0);

        // Before adding catB: nearby search for catB excludes helper
        assertThat(nearby.search(catB, 20.0, 85.0, 5000, 10, Set.of(), java.util.HashSet::new))
                .isEmpty();

        // Add catB via self-service PUT
        mvc.perform(put("/api/v1/helpers/me/categories")
                        .header("Authorization", "Bearer " + token(helperId, "HELPER"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"category_ids\":[" + catA + "," + catB + "]}"))
                .andExpect(status().isOk());

        // Nearby search for catB immediately finds helper; dispatch creates PENDING offer and helper accepts it
        assertThat(nearby.search(catB, 20.0, 85.0, 5000, 10, Set.of(), java.util.HashSet::new))
                .extracting(HelperNearbyService.Candidate::helperId)
                .contains(helperId);

        long bookingB = booking(catB, "SEARCHING", null);
        dispatch.dispatch(bookingB);
        mvc.perform(post("/api/v1/bookings/{id}/accept", bookingB)
                        .header("Authorization", "Bearer " + token(helperId, "HELPER")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("ASSIGNED"));

        // Remove catA -> nearby search for catA no longer includes helper
        mvc.perform(put("/api/v1/helpers/me/categories")
                        .header("Authorization", "Bearer " + token(helperId, "HELPER"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"category_ids\":[" + catB + "]}"))
                .andExpect(status().isOk());

        assertThat(nearby.search(catA, 20.0, 85.0, 5000, 10, Set.of(), java.util.HashSet::new))
                .isEmpty();
    }

    @Test
    void concurrentCategoryPutsAndConcurrentAcceptFinishWithoutDeadlockAndMaintainConsistency() throws Exception {
        long catA = category("ConcA-" + UUID.randomUUID());
        long catB = category("ConcB-" + UUID.randomUUID());
        long catC = category("ConcC-" + UUID.randomUUID());
        long helperId = approvedHelper(catA, 20.0, 85.0);
        jdbc.update("INSERT INTO helper_categories(helper_id, category_id) VALUES (?, ?)", helperId, catB);

        long bookingA = booking(catA, "SEARCHING", null);
        dispatch.dispatch(bookingA);

        String bearer = "Bearer " + token(helperId, "HELPER");
        ExecutorService pool = Executors.newFixedThreadPool(3);
        CountDownLatch ready = new CountDownLatch(3);
        CountDownLatch go = new CountDownLatch(1);

        try {
            Future<Integer> put1 = pool.submit(() -> {
                ready.countDown();
                go.await();
                MvcResult res = mvc.perform(put("/api/v1/helpers/me/categories")
                                .header("Authorization", bearer)
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("{\"category_ids\":[" + catA + "," + catC + "]}"))
                        .andReturn();
                return res.getResponse().getStatus();
            });
            Future<Integer> put2 = pool.submit(() -> {
                ready.countDown();
                go.await();
                MvcResult res = mvc.perform(put("/api/v1/helpers/me/categories")
                                .header("Authorization", bearer)
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("{\"category_ids\":[" + catB + "," + catC + "]}"))
                        .andReturn();
                return res.getResponse().getStatus();
            });
            Future<Integer> acceptFuture = pool.submit(() -> {
                ready.countDown();
                go.await();
                MvcResult res = mvc.perform(post("/api/v1/bookings/{id}/accept", bookingA)
                                .header("Authorization", bearer))
                        .andReturn();
                return res.getResponse().getStatus();
            });

            assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
            go.countDown();

            int st1 = put1.get(15, TimeUnit.SECONDS);
            int st2 = put2.get(15, TimeUnit.SECONDS);
            int acceptStatus = acceptFuture.get(15, TimeUnit.SECONDS);

            assertThat(st1).isEqualTo(200);
            assertThat(st2).isEqualTo(200);
            assertThat(acceptStatus).isIn(200, 409, 404);

            List<Long> finalCategories = jdbc.queryForList(
                    "SELECT category_id FROM helper_categories WHERE helper_id = ? ORDER BY category_id ASC",
                    Long.class, helperId
            );
            assertThat(finalCategories).isIn(
                    List.of(catA, catC),
                    List.of(catB, catC)
            );

            String finalOfferStatus = jdbc.queryForObject(
                    "SELECT status FROM helper_job_offers WHERE booking_id = ? AND helper_id = ?",
                    String.class, bookingA, helperId
            );
            if (!finalCategories.contains(catA)) {
                // Can only be ACCEPTED if accept won before catA removal; never left PENDING
                assertThat(finalOfferStatus).isNotEqualTo("PENDING");
            }
        } finally {
            pool.shutdownNow();
        }
    }

    private long approvedHelper(long initialCategoryId, double latitude, double longitude) {
        long id = user("HELPER");
        helpers.add(id);
        jdbc.update("INSERT INTO helper_profiles(user_id, full_name, approval_status) VALUES (?, 'Workflow Cat Helper', 'APPROVED')", id);
        jdbc.update("INSERT INTO helper_categories(helper_id, category_id) VALUES (?, ?)", id, initialCategoryId);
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
        mobile.updateLocation(auth(id, "HELPER"), new LocationRequest(latitude, longitude, 5d, Instant.now()));
        return id;
    }

    private long category(String name) {
        return jdbc.queryForObject("INSERT INTO categories(name, active) VALUES (?, true) RETURNING id", Long.class, name);
    }

    private long booking(long categoryId, String status, Long helperId) {
        return jdbc.queryForObject("""
                INSERT INTO bookings(customer_id, helper_id, category_id, booking_type, status, address_text,
                    service_location, estimated_hours, hourly_rate_snapshot, minimum_hours_snapshot, commission_percent_snapshot, estimate_amount)
                VALUES (?, ?, ?, 'INSTANT', ?::booking_status, 'Synthetic St', ST_SetSRID(ST_MakePoint(85, 20), 4326)::geography, 2, 300, 1, 10, 600) RETURNING id
                """, Long.class, customerId, helperId, categoryId, status);
    }

    private long attempt(long bookingId, String status) {
        return jdbc.queryForObject("""
                INSERT INTO helper_dispatch_attempts(booking_id, attempt_number, radius_meters, status, expires_at)
                VALUES (?, 1, 5000, ?, now() + interval '5 minutes') RETURNING id
                """, Long.class, bookingId, status);
    }

    private long user(String role) {
        return jdbc.queryForObject(
                "INSERT INTO users(phone, role) VALUES (?, ?::user_role) RETURNING id",
                Long.class, "cw-" + UUID.randomUUID().toString().substring(0, 16), role
        );
    }

    private OffsetDateTime at(Instant instant) {
        return instant.atOffset(ZoneOffset.UTC);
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
