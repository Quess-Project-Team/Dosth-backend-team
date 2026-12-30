package com.dosth.backend.helpermobile;

import static org.assertj.core.api.Assertions.assertThat;

import com.dosth.backend.dto.HelperMobileDtos.LocationRequest;
import com.dosth.backend.entity.KycDocumentType;
import com.dosth.backend.service.BookingCancellationCleanup;
import com.dosth.backend.service.HelperAcceptanceRateService;
import com.dosth.backend.service.HelperDispatchService;
import com.dosth.backend.service.HelperMobilePresenceStore;
import com.dosth.backend.service.HelperMobileService;
import com.dosth.backend.storage.LocalKycDocumentStorage;
import com.dosth.backend.validation.KycUploadValidator;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import javax.imageio.ImageIO;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@SpringBootTest
@EnabledIfEnvironmentVariable(
        named = "DOSTH_HELPER_MOBILE_TEST_URL",
        matches = "jdbc:postgresql://127\\.0\\.0\\.1:[0-9]+/dosth_helper_mobile_test_[a-z0-9_]+"
)
class HelperAcceptanceRateIntegrationTest {

    private static final String SCHEMA = "acc_rate_" + UUID.randomUUID().toString().replace("-", "");

    @DynamicPropertySource
    static void isolated(DynamicPropertyRegistry registry) {
        HelperWorkflowTestMigrations.configureCurrent(registry, SCHEMA);
    }

    @Autowired private Environment environment;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private HelperAcceptanceRateService acceptanceRateService;
    @Autowired private HelperDispatchService dispatch;
    @Autowired private HelperMobileService helperMobile;
    @Autowired private HelperMobilePresenceStore presence;
    @Autowired private LocalKycDocumentStorage storage;
    @Autowired private BookingCancellationCleanup cleanup;
    @Autowired private PlatformTransactionManager transactions;

    private long category;
    private long customer;
    private final List<Long> helpers = new ArrayList<>();
    private final List<String> files = new ArrayList<>();

    @BeforeEach
    void setUp() {
        assertThat(jdbc.queryForObject("SELECT current_database()", String.class))
                .startsWith("dosth_helper_mobile_test_");
        customer = insertUser("CUSTOMER");
        category = jdbc.queryForObject(
                "INSERT INTO categories(name) VALUES (?) RETURNING id",
                Long.class, "Cat-" + UUID.randomUUID());
    }

    @AfterEach
    void cleanPresence() {
        for (long h : helpers) {
            presence.offline(h);
        }
        helpers.clear();
        for (String key : files) {
            storage.delete(key);
        }
        files.clear();
    }

    @Test
    void formulaCoversZeroAcceptedRejectedExpiredWithdrawnAndPendingCases() {
        long helper = onboardHelper(20.0, 85.0);
        assertThat(storedRate(helper)).isEqualByComparingTo("0.00");
        assertThat(acceptanceRateService.recalculate(helper)).isEqualByComparingTo("0.00");

        // PENDING and WITHDRAWN are ignored -> 0.00
        long b1 = createSearchingBooking();
        long a1 = insertAttempt(b1, 1, "OPEN");
        insertOffer(a1, b1, helper, "WITHDRAWN");
        long b2 = createSearchingBooking();
        long a2 = insertAttempt(b2, 1, "OPEN");
        insertOffer(a2, b2, helper, "PENDING");
        assertThat(acceptanceRateService.recalculate(helper)).isEqualByComparingTo("0.00");

        // 1 ACCEPTED -> 100.00
        long b3 = createSearchingBooking();
        long a3 = insertAttempt(b3, 1, "ASSIGNED");
        insertOffer(a3, b3, helper, "ACCEPTED");
        assertThat(acceptanceRateService.recalculate(helper)).isEqualByComparingTo("100.00");

        // 1 ACCEPTED + 1 REJECTED -> 50.00
        long b4 = createSearchingBooking();
        long a4 = insertAttempt(b4, 1, "OPEN");
        insertOffer(a4, b4, helper, "REJECTED");
        assertThat(acceptanceRateService.recalculate(helper)).isEqualByComparingTo("50.00");

        // 1 ACCEPTED + 1 REJECTED + 1 EXPIRED -> 33.33
        long b5 = createSearchingBooking();
        long a5 = insertAttempt(b5, 1, "EXPIRED");
        insertOffer(a5, b5, helper, "EXPIRED");
        assertThat(acceptanceRateService.recalculate(helper)).isEqualByComparingTo("33.33");
        assertThat(storedRate(helper)).isEqualByComparingTo("33.33");
    }

    @Test
    void dispatchTransitionsUpdateAcceptanceRateAndIgnoreWithdrawals() {
        long helperA = onboardHelper(20.0, 85.0);
        long helperB = onboardHelper(20.001, 85.0);

        // Booking 1: A accepts (1/1 -> 100.00), B is withdrawn (remains 0.00)
        long b1 = createSearchingBooking();
        dispatch.dispatch(b1);
        dispatch.accept(auth(helperA, "HELPER"), b1);
        assertThat(storedRate(helperA)).isEqualByComparingTo("100.00");
        assertThat(storedRate(helperB)).isEqualByComparingTo("0.00");

        // Move A offline so future bookings target B cleanly
        presence.offline(helperA);

        // Booking 2: B rejects (0/1 -> 0.00)
        long b2 = createSearchingBooking();
        dispatch.dispatch(b2);
        dispatch.reject(auth(helperB, "HELPER"), b2);
        assertThat(storedRate(helperB)).isEqualByComparingTo("0.00");

        // Booking 3: B accepts (1/2 -> 50.00)
        long b3 = createSearchingBooking();
        dispatch.dispatch(b3);
        dispatch.accept(auth(helperB, "HELPER"), b3);
        assertThat(storedRate(helperB)).isEqualByComparingTo("50.00");

        // Free reservation by completing b3 so B can receive another offer
        completeBooking(b3);

        // Booking 4: offer expires via timeout (1/3 -> 33.33)
        long b4 = createSearchingBooking();
        dispatch.dispatch(b4);
        expireAttemptAndOffers(b4);
        dispatch.timeout(b4);
        assertThat(storedRate(helperB)).isEqualByComparingTo("33.33");

        // Booking 5: PENDING offer withdrawn during cancellation -> rate remains 33.33
        long b5 = createSearchingBooking();
        dispatch.dispatch(b5);
        new TransactionTemplate(transactions).executeWithoutResult(tx -> cleanup.apply(b5, Instant.now()));
        assertThat(storedRate(helperB)).isEqualByComparingTo("33.33");
        assertThat(helperMobile.profile(auth(helperB, "HELPER")).acceptanceRate()).isEqualByComparingTo("33.33");
    }

    @Test
    void concurrentOfferDecisionsConvergeWithoutLostUpdatesOrDeadlocks() throws Exception {
        long helper = onboardHelper(20.0, 85.0);
        long b1 = createSearchingBooking();
        long b2 = createSearchingBooking();
        long b3 = createSearchingBooking();
        long b4 = createSearchingBooking();
        long b5 = createSearchingBooking();

        long a1 = insertAttempt(b1, 1, "OPEN");
        long a2 = insertAttempt(b2, 1, "OPEN");
        long a3 = insertAttempt(b3, 1, "OPEN");
        long a4 = insertAttempt(b4, 1, "OPEN");
        long a5 = insertAttempt(b5, 1, "OPEN");

        insertOffer(a1, b1, helper, "PENDING");
        insertOffer(a2, b2, helper, "PENDING");
        insertOffer(a3, b3, helper, "PENDING");
        insertOffer(a4, b4, helper, "PENDING");
        insertOffer(a5, b5, helper, "PENDING");
        expireAttemptAndOffers(b4);
        expireAttemptAndOffers(b5);

        CountDownLatch ready = new CountDownLatch(5);
        CountDownLatch start = new CountDownLatch(1);
        List<Callable<Void>> tasks = List.of(
                () -> { ready.countDown(); start.await(); dispatch.accept(auth(helper, "HELPER"), b1); return null; },
                () -> { ready.countDown(); start.await(); dispatch.reject(auth(helper, "HELPER"), b2); return null; },
                () -> { ready.countDown(); start.await(); dispatch.reject(auth(helper, "HELPER"), b3); return null; },
                () -> { ready.countDown(); start.await(); dispatch.timeout(b4); return null; },
                () -> { ready.countDown(); start.await(); dispatch.timeout(b5); return null; }
        );

        var pool = Executors.newFixedThreadPool(5);
        try {
            List<Future<Void>> futures = new ArrayList<>();
            for (Callable<Void> task : tasks) {
                futures.add(pool.submit(task));
            }
            assertThat(ready.await(10, TimeUnit.SECONDS)).isTrue();
            start.countDown();
            for (Future<Void> f : futures) {
                f.get(20, TimeUnit.SECONDS);
            }
        } finally {
            pool.shutdownNow();
        }

        // 1 ACCEPTED + 2 REJECTED + 2 EXPIRED -> 20.00
        assertThat(storedRate(helper)).isEqualByComparingTo("20.00");
        assertThat(acceptanceRateService.recalculate(helper)).isEqualByComparingTo("20.00");
    }

    @Test
    void v25BackfillsHistoricalOffersAndCoversIndexWithoutDuplication() {
        String originalUrl = environment.getRequiredProperty("spring.datasource.url");
        String isolatedSchema = "acc_backfill_" + UUID.randomUUID().toString().replace("-", "");
        String url = originalUrl.contains("currentSchema=")
                ? originalUrl.replaceAll("currentSchema=[^&]+", "currentSchema=" + isolatedSchema + ",public")
                : originalUrl + (originalUrl.contains("?") ? "&" : "?") + "currentSchema=" + isolatedSchema + ",public";
        var ds = new DriverManagerDataSource(
                url,
                environment.getProperty("spring.datasource.username"),
                environment.getProperty("spring.datasource.password")
        );

        Flyway.configure().dataSource(ds).schemas(isolatedSchema).defaultSchema(isolatedSchema)
                .target("24").load().migrate();
        JdbcTemplate isoJdbc = new JdbcTemplate(ds);

        long isoCat = isoJdbc.queryForObject("INSERT INTO categories(name) VALUES ('CatBackfill') RETURNING id", Long.class);
        long isoCust = isoJdbc.queryForObject("INSERT INTO users(phone, role) VALUES ('+919100000001', 'CUSTOMER') RETURNING id", Long.class);

        long hEmpty = insertRawHelper(isoJdbc, "+919100000011", new BigDecimal("88.00"));
        long hAllAcc = insertRawHelper(isoJdbc, "+919100000012", BigDecimal.ZERO);
        long hHalf = insertRawHelper(isoJdbc, "+919100000013", BigDecimal.ZERO);
        long hThird = insertRawHelper(isoJdbc, "+919100000014", BigDecimal.ZERO);

        addRawOffer(isoJdbc, isoCust, isoCat, hAllAcc, "ACCEPTED");
        addRawOffer(isoJdbc, isoCust, isoCat, hHalf, "ACCEPTED");
        addRawOffer(isoJdbc, isoCust, isoCat, hHalf, "REJECTED");
        addRawOffer(isoJdbc, isoCust, isoCat, hThird, "ACCEPTED");
        addRawOffer(isoJdbc, isoCust, isoCat, hThird, "EXPIRED");
        addRawOffer(isoJdbc, isoCust, isoCat, hThird, "REJECTED");
        addRawOffer(isoJdbc, isoCust, isoCat, hThird, "WITHDRAWN");
        addRawOffer(isoJdbc, isoCust, isoCat, hThird, "PENDING");

        var flywayV25 = Flyway.configure().dataSource(ds).schemas(isolatedSchema).defaultSchema(isolatedSchema)
                .target("25").load();
        assertThat(flywayV25.migrate().migrationsExecuted).isEqualTo(1);
        assertThat(flywayV25.migrate().migrationsExecuted).isZero();

        assertThat(rateIn(isoJdbc, hEmpty)).isEqualByComparingTo("0.00");
        assertThat(rateIn(isoJdbc, hAllAcc)).isEqualByComparingTo("100.00");
        assertThat(rateIn(isoJdbc, hHalf)).isEqualByComparingTo("50.00");
        assertThat(rateIn(isoJdbc, hThird)).isEqualByComparingTo("33.33");

        Integer inboxIndexCount = isoJdbc.queryForObject("""
                SELECT count(*) FROM pg_indexes
                WHERE schemaname = ? AND tablename = 'helper_job_offers' AND indexname = 'idx_helper_offers_inbox'
                """, Integer.class, isolatedSchema);
        assertThat(inboxIndexCount).isEqualTo(1);
    }

    private long onboardHelper(double lat, double lon) {
        long id = insertUser("HELPER");
        helpers.add(id);
        jdbc.update("INSERT INTO helper_profiles(user_id, full_name, approval_status) VALUES (?, 'Rate Helper', 'APPROVED')", id);
        jdbc.update("INSERT INTO helper_kyc_applications(helper_id, status) VALUES (?, 'APPROVED')", id);
        try {
            var bytes = new ByteArrayOutputStream();
            ImageIO.write(new BufferedImage(1, 1, BufferedImage.TYPE_INT_RGB), "png", bytes);
            String sha = KycUploadValidator.hash(bytes.toByteArray());
            for (var type : KycDocumentType.values()) {
                String key = storage.newKey(id, type, "png");
                files.add(key);
                storage.write(key, bytes.toByteArray());
                jdbc.update("""
                        INSERT INTO kyc_documents(helper_id, document_type, object_key, status, original_filename,
                                                  media_type, size_bytes, sha256, uploaded_at, revision, is_current)
                        VALUES (?, ?, ?, 'APPROVED', 'synthetic.png', 'image/png', ?, ?, now(), 1, true)
                        """, id, type.name(), key, bytes.size(), sha);
            }
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
        jdbc.update("INSERT INTO helper_categories(helper_id, category_id) VALUES (?, ?)", id, category);
        presence.online(id, Instant.now());
        presence.location(id, new LocationRequest(lat, lon, 5d, Instant.now()), Instant.now());
        jdbc.update("""
                INSERT INTO helper_locations(helper_id, location, updated_at)
                VALUES (?, ST_SetSRID(ST_MakePoint(?, ?), 4326)::geography, now())
                ON CONFLICT (helper_id) DO UPDATE SET location = EXCLUDED.location, updated_at = now()
                """, id, lon, lat);
        return id;
    }

    private long insertUser(String role) {
        return jdbc.queryForObject(
                "INSERT INTO users(phone, role) VALUES (?, ?::user_role) RETURNING id",
                Long.class,
                "acc-" + UUID.randomUUID().toString().substring(0, 12),
                role
        );
    }

    private long createSearchingBooking() {
        return jdbc.queryForObject("""
                INSERT INTO bookings(customer_id, category_id, booking_type, status, address_text, service_location,
                                     estimated_hours, hourly_rate_snapshot, minimum_hours_snapshot, commission_percent_snapshot, estimate_amount)
                VALUES (?, ?, 'INSTANT', 'SEARCHING', 'Synthetic', ST_SetSRID(ST_MakePoint(85, 20), 4326)::geography,
                        1, 300, 1, 10, 300)
                RETURNING id
                """, Long.class, customer, category);
    }

    private long insertAttempt(long bookingId, int attemptNumber, String status) {
        return jdbc.queryForObject("""
                INSERT INTO helper_dispatch_attempts(booking_id, attempt_number, radius_meters, status, expires_at, fanout_complete, notification_complete)
                VALUES (?, ?, 5000, ?, now() + interval '5 minutes', true, true)
                RETURNING id
                """, Long.class, bookingId, attemptNumber, status);
    }

    private void insertOffer(long attemptId, long bookingId, long helperId, String status) {
        jdbc.update("""
                INSERT INTO helper_job_offers(attempt_id, booking_id, helper_id, status, created_at, expires_at)
                VALUES (?, ?, ?, ?, now(), now() + interval '5 minutes')
                """, attemptId, bookingId, helperId, status);
    }

    private void expireAttemptAndOffers(long bookingId) {
        jdbc.update("UPDATE helper_dispatch_attempts SET expires_at = now() - interval '2 seconds' WHERE booking_id = ?", bookingId);
        jdbc.update("""
                UPDATE helper_job_offers
                SET created_at = now() - interval '10 seconds',
                    expires_at = now() - interval '2 seconds'
                WHERE booking_id = ? AND status = 'PENDING'
                """, bookingId);
    }

    private void completeBooking(long bookingId) {
        jdbc.update("UPDATE bookings SET status = 'COMPLETED' WHERE id = ?", bookingId);
        jdbc.update("UPDATE helper_booking_reservations SET released_at = now() WHERE booking_id = ?", bookingId);
    }

    private BigDecimal storedRate(long helperId) {
        return jdbc.queryForObject("SELECT acceptance_rate FROM helper_profiles WHERE user_id = ?", BigDecimal.class, helperId);
    }

    private JwtAuthenticationToken auth(long id, String role) {
        Jwt jwt = Jwt.withTokenValue("synthetic")
                .header("alg", "HS256")
                .subject(Long.toString(id))
                .expiresAt(Instant.now().plusSeconds(600))
                .build();
        return new JwtAuthenticationToken(jwt, List.of(new SimpleGrantedAuthority("ROLE_" + role)));
    }

    private static long insertRawHelper(JdbcTemplate jdbcTemplate, String phone, BigDecimal rate) {
        long id = jdbcTemplate.queryForObject(
                "INSERT INTO users(phone, role) VALUES (?, 'HELPER'::user_role) RETURNING id",
                Long.class, phone);
        jdbcTemplate.update(
                "INSERT INTO helper_profiles(user_id, full_name, approval_status, acceptance_rate) VALUES (?, 'Backfill Helper', 'APPROVED', ?)",
                id, rate);
        return id;
    }

    private static void addRawOffer(JdbcTemplate jdbcTemplate, long customerId, long categoryId, long helperId, String status) {
        long booking = jdbcTemplate.queryForObject("""
                INSERT INTO bookings(customer_id, category_id, booking_type, status, address_text, service_location,
                                     estimated_hours, hourly_rate_snapshot, minimum_hours_snapshot, commission_percent_snapshot, estimate_amount)
                VALUES (?, ?, 'INSTANT', 'SEARCHING', 'Backfill', ST_SetSRID(ST_MakePoint(85, 20), 4326)::geography,
                        1, 300, 1, 10, 300)
                RETURNING id
                """, Long.class, customerId, categoryId);
        long attempt = jdbcTemplate.queryForObject("""
                INSERT INTO helper_dispatch_attempts(booking_id, attempt_number, radius_meters, status, expires_at)
                VALUES (?, 1, 5000, 'EXPIRED', now() + interval '5 minutes')
                RETURNING id
                """, Long.class, booking);
        jdbcTemplate.update("""
                INSERT INTO helper_job_offers(attempt_id, booking_id, helper_id, status, created_at, expires_at)
                VALUES (?, ?, ?, ?, now(), now() + interval '5 minutes')
                """, attempt, booking, helperId, status);
    }

    private static BigDecimal rateIn(JdbcTemplate jdbcTemplate, long helperId) {
        return jdbcTemplate.queryForObject("SELECT acceptance_rate FROM helper_profiles WHERE user_id = ?", BigDecimal.class, helperId);
    }
}
