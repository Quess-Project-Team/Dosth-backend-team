package com.dosth.backend.helpermobile;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.mockingDetails;

import com.dosth.backend.dto.HelperMobileDtos.LocationRequest;
import com.dosth.backend.entity.KycDocumentType;
import com.dosth.backend.service.HelperMobilePresenceStore;
import com.dosth.backend.service.HelperNearbyService;
import com.dosth.backend.service.HelperDispatchService;
import com.dosth.backend.service.HelperSchedulingService;
import com.dosth.backend.repository.HelperBookingRepository;
import com.dosth.backend.storage.LocalKycDocumentStorage;
import com.dosth.backend.validation.KycUploadValidator;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.nio.file.Path;
import java.sql.Connection;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import javax.imageio.ImageIO;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

/** Bounded real integrations. Spies count calls and always delegate to real Redis/storage. */
@SpringBootTest(properties = {"helper.mobile.presence-ttl=600s", "helper.mobile.location-max-age=300s"})
@Import(HelperMatchingPerformanceIntegrationTest.Instrumentation.class)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@EnabledIfEnvironmentVariable(named = "DOSTH_HELPER_MOBILE_TEST_URL",
        matches = "jdbc:postgresql://127\\.0\\.0\\.1:[0-9]+/dosth_helper_mobile_test_[a-z0-9_]+")
class HelperMatchingPerformanceIntegrationTest {
    @DynamicPropertySource
    static void isolated(DynamicPropertyRegistry registry) {
        String schema = HelperWorkflowTestMigrations.SCHEMA + "_perf";
        HelperWorkflowTestMigrations.configureCurrent(registry, schema,
                Path.of(System.getProperty("java.io.tmpdir"), schema, "storage"));
    }

    @Autowired private JdbcTemplate jdbc;
    @Autowired private HelperNearbyService nearby;
    @Autowired private HelperDispatchService dispatch;
    @Autowired private HelperSchedulingService schedules;
    @Autowired private HelperBookingRepository bookings;
    @MockitoSpyBean private HelperMobilePresenceStore presence;
    @MockitoSpyBean private LocalKycDocumentStorage storage;
    private final List<Long> helpers = new ArrayList<>();
    private final List<String> files = new ArrayList<>();
    private long category;
    private record Fixture(long id, int rating, int acceptance) {}
    private record Measurement(double millis, long sql, long redis, long documents) {}

    @AfterEach
    void cleanup() {
        Instrumentation.collecting.set(false);
        for (long helper : helpers) presence.offline(helper);
        for (String file : files) storage.delete(file);
    }

    @Test
    void boundedMatchingPreservesRankingAndReportsRealIntegrationCost() throws Exception {
        int count = Integer.getInteger("helper.matching.benchmark.candidates", 32);
        int repeats = Integer.getInteger("helper.matching.benchmark.repeats", 3);
        assertThat(count).isBetween(2, 1000);
        assertThat(repeats).isBetween(3, 15);
        var fixtures = seed(count);
        var expected = fixtures.stream().sorted(Comparator.comparingInt(Fixture::rating).reversed()
                .thenComparing(Comparator.comparingInt(Fixture::acceptance).reversed())
                .thenComparingLong(Fixture::id)).limit(100).map(Fixture::id).toList();
        assertThat(ids()).isEqualTo(expected); // warm caches before timing
        List<Measurement> samples = new ArrayList<>();
        for (int sample = 0; sample < repeats; sample++) {
            clearInvocations(presence, storage);
            Instrumentation.statements.set(0);
            Instrumentation.collecting.set(true);
            long started = System.nanoTime();
            try {
                assertThat(ids()).isEqualTo(expected);
            } finally {
                Instrumentation.collecting.set(false);
            }
            var measured = new Measurement((System.nanoTime() - started) / 1_000_000d,
                    Instrumentation.statements.get(), calls(presence, "read"), calls(storage, "open"));
            assertThat(measured.redis()).isEqualTo(count);
            assertThat(measured.documents()).isEqualTo(4L * count);
            assertThat(measured.sql()).as("bounded SQL round trips with unchanged integrity checks").isLessThanOrEqualTo(4L * count);
            samples.add(measured);
        }
        var elapsed = samples.stream().mapToDouble(Measurement::millis).sorted().toArray();
        System.out.printf(java.util.Locale.ROOT,
                "MATCHING_BENCH candidates=%d repeats=%d sql=%d redis=%d documents=%d median_ms=%.3f p95_ms=%.3f%n",
                count, repeats, samples.getFirst().sql(), samples.getFirst().redis(), samples.getFirst().documents(),
                elapsed[elapsed.length / 2], elapsed[(int) Math.ceil(elapsed.length * .95) - 1]);
        try (var workers = Executors.newFixedThreadPool(2)) {
            long started = System.nanoTime();
            var first = workers.submit(this::ids);
            var second = workers.submit(this::ids);
            assertThat(first.get(60, TimeUnit.SECONDS)).isEqualTo(expected);
            assertThat(second.get(60, TimeUnit.SECONDS)).isEqualTo(expected);
            System.out.printf(java.util.Locale.ROOT, "MATCHING_CONCURRENT candidates=%d workers=2 wall_ms=%.3f%n",
                    count, (System.nanoTime() - started) / 1_000_000d);
        }
        var plan = jdbc.queryForList("""
                EXPLAIN SELECT h.user_id FROM helper_profiles h JOIN users u ON u.id=h.user_id
                JOIN helper_categories hc ON hc.helper_id=h.user_id JOIN helper_locations l ON l.helper_id=h.user_id
                WHERE hc.category_id=? AND u.status='ACTIVE' AND h.approval_status='APPROVED'
                AND l.updated_at>=now()-interval '5 minutes'
                """, category);
        System.out.println("MATCHING_PLAN " + plan);
    }

    @Test
    void currentStateIntegrityAndRedisCoordinatesRemainAuthoritative() throws Exception {
        seed(8);
        long movedNear = helpers.get(0), movedFar = helpers.get(1);
        jdbc.update("UPDATE helper_locations SET location=ST_SetSRID(ST_MakePoint(0,0),4326)::geography WHERE helper_id=?", movedNear);
        presence.location(movedFar, new LocationRequest(0d, 0d, 5d, Instant.now().plusMillis(1)), Instant.now());
        jdbc.update("UPDATE helper_profiles SET approval_status='REJECTED' WHERE user_id=?", helpers.get(2));
        jdbc.update("UPDATE users SET status='SUSPENDED' WHERE id=?", helpers.get(3));
        jdbc.update("UPDATE helper_kyc_applications SET status='REJECTED' WHERE helper_id=?", helpers.get(4));
        storage.delete(files.get(KycDocumentType.values().length * 5));
        presence.offline(helpers.get(6));
        long stale = helpers.get(7);
        presence.offline(stale);
        presence.online(stale, Instant.now());
        presence.location(stale, new LocationRequest(20d, 85d, 5d, Instant.now().minusSeconds(301)), Instant.now());
        assertThat(ids()).containsExactly(movedNear);
        assertThat(nearby.search(category, 20, 85, 5000, 100, Set.of(movedNear))).isEmpty();
    }

    @Test
    void dispatchFindsCandidate101WhenFirstHundredHaveImmediateWork() throws Exception {
        var ranked=ranked(seed(101));
        long customer=customer(),target=booking(customer,null,null);
        String placeholders=String.join(",",java.util.Collections.nCopies(100,"?"));
        List<Object> arguments=new ArrayList<>(List.of(customer,category));
        arguments.addAll(ranked.subList(0,100));
        jdbc.update("""
            INSERT INTO bookings(customer_id,helper_id,category_id,booking_type,status,address_text,service_location,
                estimated_hours,hourly_rate_snapshot,minimum_hours_snapshot,commission_percent_snapshot,estimate_amount,assigned_at)
            SELECT ?,h.user_id,?,'INSTANT','ASSIGNED','Synthetic busy work',ST_SetSRID(ST_MakePoint(85,20),4326)::geography,
                2,300,1,10,600,now() FROM helper_profiles h WHERE h.user_id IN (%s)
            """.formatted(placeholders),arguments.toArray());
        dispatch.dispatch(target);
        assertThat(pending(target)).containsExactly(ranked.get(100));
        dispatch.dispatch(target);
        assertThat(pending(target)).containsExactly(ranked.get(100));
        assertThat(jdbc.queryForObject("SELECT count(*) FROM helper_dispatch_attempts WHERE booking_id=?",Integer.class,target)).isEqualTo(1);
    }

    @Test
    void dispatchFindsCandidate101WhenFirstHundredWerePreviouslyOffered() throws Exception {
        var ranked=ranked(seed(101));
        long target=booking(customer(),null,null);
        long attempt=jdbc.queryForObject("""
            INSERT INTO helper_dispatch_attempts(booking_id,attempt_number,radius_meters,status,expires_at)
            VALUES (?,1,5000,'EXPIRED',now()-interval '1 minute') RETURNING id
            """,Long.class,target);
        for(long id:ranked.subList(0,100))jdbc.update("""
            INSERT INTO helper_job_offers(attempt_id,booking_id,helper_id,status,created_at,expires_at)
            VALUES (?,?,?,'EXPIRED',now()-interval '2 minutes',now()-interval '1 minute')
            """,attempt,target,id);
        dispatch.dispatch(target);
        assertThat(pending(target)).containsExactly(ranked.get(100));
        assertThat(jdbc.queryForObject("SELECT count(*) FROM helper_job_offers WHERE booking_id=?",Integer.class,target)).isEqualTo(101);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM helper_dispatch_attempts WHERE booking_id=?",Integer.class,target)).isEqualTo(2);
    }

    @Test
    void globalRankingAcross601CandidatesUsesBatchedRealSpatialQueries() throws Exception {
        var expected=ranked(seed(601)).subList(0,100);
        clearInvocations(presence,storage);
        Instrumentation.statements.set(0);Instrumentation.collecting.set(true);
        long started=System.nanoTime();
        try{assertThat(ids()).isEqualTo(expected);}
        finally{Instrumentation.collecting.set(false);}
        long queries=Instrumentation.statements.get();
        assertThat(calls(presence,"read")).isEqualTo(601);
        assertThat(calls(storage,"open")).isEqualTo(4L*601);
        // Three eligibility reads per candidate, three ID pages and three spatial batches, plus the upper bound.
        assertThat(queries).isEqualTo(3L*601+7);
        System.out.printf(java.util.Locale.ROOT,"MATCHING_PAGED candidates=601 sql=%d redis=%d documents=%d wall_ms=%.3f%n",
            queries,calls(presence,"read"),calls(storage,"open"),(System.nanoTime()-started)/1_000_000d);
    }

    @Test
    void batchSchedulingMatchesScalarReservationLegacyAndWindowChecks() throws Exception {
        seed(4);long owner=customer();Instant now=Instant.now(),start=now.plusSeconds(3600);
        for(long helper:helpers)jdbc.update("INSERT INTO helper_scheduling_preferences(helper_id,availability_configured,updated_at) VALUES (?,true,now())",helper);
        long reserved=booking(owner,helpers.get(0),null),legacy=booking(owner,helpers.get(1),null);
        jdbc.update("INSERT INTO helper_booking_reservations(booking_id,helper_id,occupied_start,occupied_end) VALUES (?,?,?,?)",
            reserved,helpers.get(0),at(now.minusSeconds(30)),at(now.plusSeconds(14400)));
        for(long helper:List.of(helpers.get(0),helpers.get(1),helpers.get(3)))jdbc.update(
            "INSERT INTO helper_availability_windows(helper_id,starts_at,ends_at,zone_id) VALUES (?,?,?,'UTC')",
            helper,at(now),at(now.plusSeconds(18000)));
        var immediate=bookings.find(booking(owner,null,null),false);
        var scheduled=bookings.find(booking(owner,null,start),false);
        for(var context:List.of(immediate,scheduled)){
            Set<Long> scalar=helpers.stream().filter(id->schedules.available(id,context,now)).collect(java.util.stream.Collectors.toSet());
            assertThat(schedules.available(helpers,context,now)).isEqualTo(scalar);
        }
        assertThat(schedules.available(helpers,immediate,now)).containsExactlyInAnyOrder(helpers.get(2),helpers.get(3));
        // An explicitly configured empty schedule is unavailable for scheduled work.
        assertThat(schedules.available(helpers,scheduled,now)).containsExactly(helpers.get(3));
        assertThat(legacy).isPositive();
    }

    @Test
    void postgisDistanceAndRadiusUseFreshRedisCoordinates() throws Exception {
        seed(2);long close=helpers.get(0),far=helpers.get(1);
        presence.location(close,new LocationRequest(20d,85.01d,5d,Instant.now().plusMillis(1)),Instant.now());
        presence.location(far,new LocationRequest(0d,0d,5d,Instant.now().plusMillis(1)),Instant.now());
        double distance=jdbc.queryForObject("SELECT ST_Distance(ST_SetSRID(ST_MakePoint(85.01,20),4326)::geography,ST_SetSRID(ST_MakePoint(85,20),4326)::geography)",Double.class);
        assertThat(nearby.search(category,20,85,distance+.01,10,Set.of())).singleElement()
            .satisfies(candidate->{assertThat(candidate.helperId()).isEqualTo(close);assertThat(candidate.distanceMeters()).isCloseTo(distance,org.assertj.core.data.Offset.offset(.001));});
        assertThat(nearby.search(category,20,85,distance-.01,10,Set.of())).isEmpty();
    }

    private List<Long> ranked(List<Fixture> fixtures){
        return fixtures.stream().sorted(Comparator.comparingInt(Fixture::rating).reversed()
            .thenComparing(Comparator.comparingInt(Fixture::acceptance).reversed()).thenComparingLong(Fixture::id))
            .map(Fixture::id).toList();
    }
    private long customer(){return jdbc.queryForObject("INSERT INTO users(phone,role,status) VALUES (?,'CUSTOMER','ACTIVE') RETURNING id",Long.class,"match-"+UUID.randomUUID().toString().substring(0,12));}
    private long booking(long customer,Long helper,Instant scheduled){
        return jdbc.queryForObject("""
            INSERT INTO bookings(customer_id,helper_id,category_id,booking_type,status,address_text,service_location,scheduled_at,
                estimated_hours,hourly_rate_snapshot,minimum_hours_snapshot,commission_percent_snapshot,estimate_amount,assigned_at)
            VALUES (?,?,?,?::booking_type,?::booking_status,'Synthetic matching',ST_SetSRID(ST_MakePoint(85,20),4326)::geography,?,2,300,1,10,600,?) RETURNING id
            """,Long.class,customer,helper,category,scheduled==null?"INSTANT":"SCHEDULED",helper==null?"SEARCHING":"ASSIGNED",
            scheduled==null?null:at(scheduled),helper==null?null:at(Instant.now().minusSeconds(1)));
    }
    private List<Long> pending(long booking){return jdbc.queryForList("SELECT helper_id FROM helper_job_offers WHERE booking_id=? AND status='PENDING' ORDER BY id",Long.class,booking);}
    private java.time.OffsetDateTime at(Instant time){return time.atOffset(java.time.ZoneOffset.UTC);}

    private List<Long> ids() {
        return nearby.search(category, 20, 85, 5000, 100, Set.of()).stream()
                .map(HelperNearbyService.Candidate::helperId).toList();
    }

    private List<Fixture> seed(int count) throws Exception {
        assertThat(jdbc.queryForObject("SELECT current_database()", String.class)).startsWith("dosth_helper_mobile_test_");
        assertThat(jdbc.queryForObject("SELECT current_schema()", String.class)).endsWith("_perf");
        category = jdbc.queryForObject("INSERT INTO categories(name) VALUES (?) RETURNING id", Long.class, "benchmark-" + UUID.randomUUID());
        var output = new ByteArrayOutputStream();
        ImageIO.write(new BufferedImage(1, 1, BufferedImage.TYPE_INT_RGB), "png", output);
        byte[] image = output.toByteArray();
        String hash = KycUploadValidator.hash(image);
        List<Fixture> result = new ArrayList<>();
        for (int index = 0; index < count; index++) {
            long id = jdbc.queryForObject("INSERT INTO users(phone,role,status) VALUES (?,'HELPER','ACTIVE') RETURNING id",
                    Long.class, "perf-" + UUID.randomUUID().toString().substring(0, 12));
            helpers.add(id);
            int rating = index % 5, acceptance = index % 3;
            jdbc.update("INSERT INTO helper_profiles(user_id,full_name,approval_status,rating_average,rating_count,acceptance_rate) VALUES (?,'Synthetic benchmark','APPROVED',?,1,?)", id, rating, acceptance);
            jdbc.update("INSERT INTO helper_categories(helper_id,category_id) VALUES (?,?)", id, category);
            jdbc.update("INSERT INTO helper_kyc_applications(helper_id,status) VALUES (?,'APPROVED')", id);
            for (var type : KycDocumentType.values()) {
                String key = storage.newKey(id, type, "png");
                storage.write(key, image);
                files.add(key);
                jdbc.update("""
                        INSERT INTO kyc_documents(helper_id,document_type,object_key,status,original_filename,media_type,size_bytes,sha256,uploaded_at,revision,is_current)
                        VALUES (?,?,?,'APPROVED','synthetic.png','image/png',?,?,now(),1,true)
                        """, id, type.name(), key, image.length, hash);
            }
            jdbc.update("INSERT INTO helper_locations(helper_id,location,updated_at) VALUES (?,ST_SetSRID(ST_MakePoint(85,20),4326)::geography,now())", id);
            presence.online(id, Instant.now());
            presence.location(id, new LocationRequest(20d, 85d, 5d, Instant.now()), Instant.now());
            result.add(new Fixture(id, rating, acceptance));
        }
        return result;
    }

    private long calls(Object spy, String method) {
        return mockingDetails(spy).getInvocations().stream().filter(call -> call.getMethod().getName().equals(method)).count();
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class Instrumentation {
        static final AtomicBoolean collecting = new AtomicBoolean();
        static final AtomicLong statements = new AtomicLong();

        @Bean
        static BeanPostProcessor countSqlStatements() {
            return new BeanPostProcessor() {
                @Override
                public Object postProcessAfterInitialization(Object bean, String name) {
                    if (!(bean instanceof DataSource) || !name.equals("dataSource")) return bean;
                    return Proxy.newProxyInstance(DataSource.class.getClassLoader(),
                            new Class<?>[]{DataSource.class, AutoCloseable.class}, (proxy, method, args) -> {
                                try {
                                    Object value = bean.getClass().getMethod(method.getName(), method.getParameterTypes()).invoke(bean, args);
                                    if (!(value instanceof Connection connection)) return value;
                                    return Proxy.newProxyInstance(Connection.class.getClassLoader(), new Class<?>[]{Connection.class},
                                            (connectionProxy, operation, parameters) -> {
                                                if (collecting.get() && (operation.getName().equals("prepareStatement")
                                                        || operation.getName().equals("createStatement"))) statements.incrementAndGet();
                                                try { return operation.invoke(connection, parameters); }
                                                catch (InvocationTargetException failure) { throw failure.getCause(); }
                                            });
                                } catch (InvocationTargetException failure) { throw failure.getCause(); }
                            });
                }
            };
        }
    }
}
