package com.dosth.backend.helpermobile;

import com.dosth.backend.common.exception.ApiException;
import com.dosth.backend.dto.HelperMobileDtos.*;
import com.dosth.backend.entity.KycDocumentType;
import com.dosth.backend.service.HelperMobilePresenceStore;
import com.dosth.backend.service.HelperMobileService;
import com.dosth.backend.storage.LocalKycDocumentStorage;
import com.dosth.backend.validation.KycUploadValidator;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.nio.file.Path;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.*;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.*;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** Opt-in guard prevents these new tests from ever targeting the shared development database. */
@SpringBootTest
@AutoConfigureMockMvc
@Transactional
@EnabledIfEnvironmentVariable(named = "DOSTH_HELPER_MOBILE_TEST_URL",
        matches = "jdbc:postgresql://127\\.0\\.0\\.1:5432/dosth_helper_mobile_test_[a-z0-9_]+")
class HelperMobileApiIntegrationTest {
    private static final String PREFIX = "dosth:helper-mobile:test:" + UUID.randomUUID() + ":";
    @DynamicPropertySource
    static void isolatedResources(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> System.getenv("DOSTH_HELPER_MOBILE_TEST_URL"));
        registry.add("spring.data.redis.database", () -> 15);
        registry.add("helper.mobile.redis-key-prefix", () -> PREFIX);
        registry.add("kyc.storage.root", () -> Path.of("target", "helper-mobile-tests", PREFIX.replace(':', '_')).toAbsolutePath().toString());
    }

    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate jdbc;
    @Autowired JwtEncoder encoder;
    @Autowired StringRedisTemplate redis;
    @Autowired LocalKycDocumentStorage storage;
    @Autowired HelperMobileService service;
    @MockitoSpyBean HelperMobilePresenceStore presence;
    @Value("${jwt.issuer}") String issuer;
    @Value("${jwt.app-audience}") String audience;
    private final List<Long> helpers = new ArrayList<>();
    private final List<String> files = new ArrayList<>();

    @BeforeEach void isolationGuard() {
        assertThat(jdbc.queryForObject("SELECT current_database()", String.class)).startsWith("dosth_helper_mobile_test_");
    }

    @AfterEach void removeOnlyOwnedEphemeralResources() {
        for (long id : helpers) redis.delete(PREFIX + "presence:" + id);
        for (String key : files) storage.delete(key);
    }

    @Test void profileIncludesOwnedOperationalFieldsButNoPrivateKycEvidence() throws Exception {
        long helper = helper(false);
        long other = helper(false);
        mvc.perform(as(get("/api/v1/helpers/me/profile"), helper, "HELPER"))
                .andExpect(status().isOk()).andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.helper_id").value(helper)).andExpect(jsonPath("$.full_name").value("Synthetic Helper"))
                .andExpect(jsonPath("$.kyc_status").value("DRAFT")).andExpect(jsonPath("$.categories").isArray())
                .andExpect(jsonPath("$.documents").doesNotExist()).andExpect(jsonPath("$.personal_information").doesNotExist());
        assertThat(other).isNotEqualTo(helper);
    }

    @Test void profilePatchIsAuditedAndPreservesLegalIdentityApprovalAndMetrics() throws Exception {
        long helper = helper(true);
        jdbc.update("UPDATE helper_kyc_applications SET full_legal_name='Synthetic Legal Identity' WHERE helper_id=?", helper);
        mvc.perform(as(patch("/api/v1/helpers/me/profile").contentType("application/json")
                        .content("{\"full_name\":\" Updated Display \"}"), helper, "HELPER"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.full_name").value("Updated Display"))
                .andExpect(jsonPath("$.approval_status").value("APPROVED"));
        assertThat(jdbc.queryForObject("SELECT full_legal_name FROM helper_kyc_applications WHERE helper_id=?", String.class, helper)).isEqualTo("Synthetic Legal Identity");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM audit_logs WHERE actor_user_id=? AND action='HELPER_SELF_PROFILE_UPDATED'", Long.class, helper)).isEqualTo(1);
        mvc.perform(as(patch("/api/v1/helpers/me/profile").contentType("application/json")
                .content("{\"full_name\":\"Updated Display\"}"), helper, "HELPER")).andExpect(status().isOk());
        assertThat(jdbc.queryForObject("SELECT count(*) FROM audit_logs WHERE actor_user_id=? AND action='HELPER_SELF_PROFILE_UPDATED'", Long.class, helper)).isEqualTo(1);
    }

    @Test void profileMassAssignmentAndInvalidNamesAreRejectedWithoutMutation() throws Exception {
        long helper = helper(false);
        for (String body : new String[]{"{\"full_name\":\"\"}", "{\"phone\":\"changed\"}",
                "{\"full_name\":\"Changed\",\"rating_average\":5}", "{\"full_name\":null}"}) {
            mvc.perform(as(patch("/api/v1/helpers/me/profile").contentType("application/json").content(body), helper, "HELPER"))
                    .andExpect(status().isBadRequest());
        }
        assertThat(jdbc.queryForObject("SELECT full_name FROM helper_profiles WHERE user_id=?", String.class, helper)).isEqualTo("Synthetic Helper");
    }

    @Test void malformedAndUnsupportedRequestFormatsReturnSafeClientErrors() throws Exception {
        long helper = helper(false);
        mvc.perform(as(patch("/api/v1/helpers/me/profile").contentType("application/json").content("{"), helper, "HELPER"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("VALIDATION_ERROR"));
        mvc.perform(as(patch("/api/v1/helpers/me/profile").contentType("text/plain").content("name"), helper, "HELPER"))
                .andExpect(status().isUnsupportedMediaType());
        mvc.perform(as(post("/api/v1/helpers/availability").contentType("application/json").content("{\"online\":\"true\"}"), helper, "HELPER"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.fieldErrors[0].field").value("online"));
    }

    @Test void allNewSurfacesRequireHelperAuthentication() throws Exception {
        long helper = helper(false);
        for (String path : List.of("/api/v1/helpers/me/profile")) {
            mvc.perform(get(path)).andExpect(status().isUnauthorized());
            mvc.perform(as(get(path), helper, "CUSTOMER")).andExpect(status().isForbidden());
            mvc.perform(as(get(path), helper, "ADMIN")).andExpect(status().isForbidden());
        }
        for (String path : List.of("/api/v1/helpers/availability", "/api/v1/helpers/location")) {
            mvc.perform(post(path).contentType("application/json").content("{}")).andExpect(status().isUnauthorized());
            mvc.perform(as(post(path).contentType("application/json").content("{}"), helper, "CUSTOMER")).andExpect(status().isForbidden());
        }
        mvc.perform(patch("/api/v1/helpers/me/profile").contentType("application/json").content("{}"))
                .andExpect(status().isUnauthorized());
    }

    @Test void staleJwtCannotBypassCurrentAccountOrRoleRestrictions() throws Exception {
        long helper = helper(false);
        String token = token(Long.toString(helper), "HELPER", Instant.now().plusSeconds(300));
        jdbc.update("UPDATE users SET status='DEACTIVATED' WHERE id=?", helper);
        mvc.perform(get("/api/v1/helpers/me/profile").header("Authorization", "Bearer " + token)).andExpect(status().isForbidden());
        jdbc.update("UPDATE users SET status='ACTIVE' WHERE id=?", helper);
        jdbc.update("UPDATE helper_profiles SET approval_status='SUSPENDED' WHERE user_id=?", helper);
        mvc.perform(get("/api/v1/helpers/me/profile").header("Authorization", "Bearer " + token)).andExpect(status().isForbidden());
        mvc.perform(get("/api/v1/helpers/me/profile").header("Authorization", "Bearer " + token("bad-subject", "HELPER", Instant.now().plusSeconds(300))))
                .andExpect(status().isForbidden());
        mvc.perform(get("/api/v1/helpers/me/profile").header("Authorization", "Bearer " + token(Long.toString(helper), "HELPER", Instant.now().minusSeconds(120))))
                .andExpect(status().isUnauthorized());
    }

    @Test void pendingAndRejectedHelpersCannotGoOnlineButMayReadProfileWithAnExistingToken() throws Exception {
        long helper = helper(false);
        for (String approval : List.of("PENDING_APPROVAL", "REJECTED")) {
            jdbc.update("UPDATE helper_profiles SET approval_status=?::helper_approval_status WHERE user_id=?", approval, helper);
            mvc.perform(as(post("/api/v1/helpers/availability").contentType("application/json").content("{\"online\":true}"), helper, "HELPER"))
                    .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("HELPER_NOT_ELIGIBLE"));
            mvc.perform(as(get("/api/v1/helpers/me/profile"), helper, "HELPER")).andExpect(status().isOk());
        }
        assertThat(redis.hasKey(PREFIX + "presence:" + helper)).isFalse();
    }

    @Test void approvedHelperCanGoOnlineAndOfflineWithAnExpiringLease() throws Exception {
        long helper = helper(true);
        mvc.perform(as(post("/api/v1/helpers/availability").contentType("application/json").content("{\"online\":true}"), helper, "HELPER"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("ONLINE"))
                .andExpect(jsonPath("$.eligible").value(true)).andExpect(jsonPath("$.location_fresh").value(false));
        assertThat(redis.getExpire(PREFIX + "presence:" + helper)).isBetween(1L, 120L);
        mvc.perform(as(post("/api/v1/helpers/availability").contentType("application/json").content("{\"online\":false}"), helper, "HELPER"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("OFFLINE"));
        assertThat(redis.hasKey(PREFIX + "presence:" + helper)).isFalse();
    }

    @Test void unavailableApprovedEvidencePreventsOnlinePresence() throws Exception {
        long helper = helper(true);
        storage.delete(files.getFirst());
        mvc.perform(as(post("/api/v1/helpers/availability").contentType("application/json").content("{\"online\":true}"), helper, "HELPER"))
                .andExpect(status().isForbidden());
        assertThat(redis.hasKey(PREFIX + "presence:" + helper)).isFalse();
    }

    @Test void locationUsesLongitudeLatitudePostgisOrderAndThrottlesSnapshots() throws Exception {
        long helper = helper(true);
        service.setAvailability(auth(helper), new AvailabilityRequest(true));
        Instant first = Instant.now().minusSeconds(2);
        mvc.perform(as(post("/api/v1/helpers/location").contentType("application/json").content(locationJson(20.25, 85.75, first)), helper, "HELPER"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.location_fresh").value(true));
        assertThat(jdbc.queryForObject("SELECT ST_X(location::geometry) FROM helper_locations WHERE helper_id=?", Double.class, helper)).isEqualTo(85.75);
        assertThat(jdbc.queryForObject("SELECT ST_Y(location::geometry) FROM helper_locations WHERE helper_id=?", Double.class, helper)).isEqualTo(20.25);
        mvc.perform(as(post("/api/v1/helpers/location").contentType("application/json").content(locationJson(20.26, 85.76, first.plusSeconds(1))), helper, "HELPER"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.location.longitude").value(85.76));
        assertThat(jdbc.queryForObject("SELECT ST_X(location::geometry) FROM helper_locations WHERE helper_id=?", Double.class, helper)).isEqualTo(85.75);
    }

    @Test void invalidStaleFutureOutOfOrderAndForeignIdentityLocationsFail() throws Exception {
        long helper = helper(true);
        service.setAvailability(auth(helper), new AvailabilityRequest(true));
        for (String body : List.of(locationJson(91, 85, Instant.now().minusSeconds(1)),
                locationJson(20, 181, Instant.now().minusSeconds(1)), locationJson(20, 85, Instant.now().minusSeconds(61)),
                locationJson(20, 85, Instant.now().plusSeconds(60)), "{\"helper_id\":1}")) {
            mvc.perform(as(post("/api/v1/helpers/location").contentType("application/json").content(body), helper, "HELPER"))
                    .andExpect(status().isBadRequest());
        }
        Instant captured = Instant.now().minusSeconds(1);
        service.updateLocation(auth(helper), new LocationRequest(20.0, 85.0, 5.0, captured));
        mvc.perform(as(post("/api/v1/helpers/location").contentType("application/json").content(locationJson(20, 85, captured.minusSeconds(1))), helper, "HELPER"))
                .andExpect(status().isConflict());
    }

    @Test void offlineHelperCannotPublishLocationAndExpiredPresenceIsOffline() throws Exception {
        long helper = helper(true);
        mvc.perform(as(post("/api/v1/helpers/location").contentType("application/json").content(locationJson(20, 85, Instant.now().minusSeconds(1))), helper, "HELPER"))
                .andExpect(status().isConflict());
        service.setAvailability(auth(helper), new AvailabilityRequest(true));
        redis.opsForHash().put(PREFIX + "presence:" + helper, "expires_at", Long.toString(Instant.now().minusSeconds(1).toEpochMilli()));
        assertThat(presence.read(helper, Instant.now()).online()).isFalse();
    }

    @Test void offlineDoesNotCancelExistingBookingsAndStaleLocationDoesNotBecomeFreshOnRenewal() throws Exception {
        long helper = helper(true);
        long assigned = booking(helper, "ASSIGNED");
        service.setAvailability(auth(helper), new AvailabilityRequest(true));
        redis.opsForHash().putAll(PREFIX + "presence:" + helper, Map.of("latitude", "20", "longitude", "85", "accuracy", "5",
                "captured_at", Long.toString(Instant.now().minusSeconds(61).toEpochMilli()),
                "received_at", Long.toString(Instant.now().minusSeconds(61).toEpochMilli())));
        assertThat(service.setAvailability(auth(helper), new AvailabilityRequest(true)).locationFresh()).isFalse();
        service.setAvailability(auth(helper), new AvailabilityRequest(false));
        assertThat(jdbc.queryForObject("SELECT status::text FROM bookings WHERE id=?", String.class, assigned)).isEqualTo("ASSIGNED");
    }

    @Test @Transactional(propagation = Propagation.NOT_SUPPORTED)
    void redisFailureRollsBackThePostgisSnapshot() {
        long helper = helper(true);
        try {
            service.setAvailability(auth(helper), new AvailabilityRequest(true));
            doThrow(new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "HELPER_PRESENCE_UNAVAILABLE", "Unavailable"))
                    .when(presence).location(eq(helper), any(), any());
            assertThatThrownBy(() -> service.updateLocation(auth(helper), new LocationRequest(20.0, 85.0, 5.0, Instant.now().minusSeconds(1))))
                    .isInstanceOf(ApiException.class);
            assertThat(jdbc.queryForObject("SELECT count(*) FROM helper_locations WHERE helper_id=?", Long.class, helper)).isZero();
        } finally { cleanupCommitted(helper); }
    }

    @Test @Transactional(propagation = Propagation.NOT_SUPPORTED)
    void concurrentSelfUpdatesSerializeAndAuditBothCommittedChanges() throws Exception {
        long helper = helper(false);
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            CountDownLatch start = new CountDownLatch(1);
            Future<Profile> first = pool.submit(() -> { start.await(); return service.updateProfile(auth(helper), new ProfileUpdate("First Display")); });
            Future<Profile> second = pool.submit(() -> { start.await(); return service.updateProfile(auth(helper), new ProfileUpdate("Second Display")); });
            start.countDown();
            first.get(15, TimeUnit.SECONDS); second.get(15, TimeUnit.SECONDS);
            assertThat(jdbc.queryForObject("SELECT full_name FROM helper_profiles WHERE user_id=?", String.class, helper)).isIn("First Display", "Second Display");
            assertThat(jdbc.queryForObject("SELECT count(*) FROM audit_logs WHERE actor_user_id=? AND action='HELPER_SELF_PROFILE_UPDATED'", Long.class, helper)).isEqualTo(2);
        } finally { cleanupCommitted(helper); }
    }

    private long helper(boolean approved) {
        long id = jdbc.queryForObject("INSERT INTO users(phone,role,status) VALUES (?,'HELPER','ACTIVE') RETURNING id", Long.class, "hm-" + UUID.randomUUID().toString().substring(0, 16));
        helpers.add(id);
        jdbc.update("INSERT INTO helper_profiles(user_id,full_name,approval_status) VALUES (?,'Synthetic Helper',?::helper_approval_status)", id, approved ? "APPROVED" : "PENDING_APPROVAL");
        if (approved) {
            jdbc.update("INSERT INTO helper_kyc_applications(helper_id,status) VALUES (?,'APPROVED')", id);
            try {
                var bytes = new ByteArrayOutputStream();
                ImageIO.write(new BufferedImage(1, 1, BufferedImage.TYPE_INT_RGB), "png", bytes);
                for (var type : KycDocumentType.values()) {
                    String key = storage.newKey(id, type, "png"); files.add(key); storage.write(key, bytes.toByteArray());
                    jdbc.update("""
                            INSERT INTO kyc_documents(helper_id,document_type,object_key,status,original_filename,
                            media_type,size_bytes,sha256,uploaded_at,revision,is_current)
                            VALUES (?,?,?,'APPROVED','synthetic.png','image/png',?,?,now(),1,true)
                            """, id, type.name(), key, bytes.size(), KycUploadValidator.hash(bytes.toByteArray()));
                }
            } catch (Exception e) { throw new IllegalStateException("Synthetic KYC fixture failed", e); }
        }
        return id;
    }

    private long booking(long helper, String status) {
        long customer = jdbc.queryForObject("INSERT INTO users(phone,role) VALUES (?,'CUSTOMER') RETURNING id", Long.class, "hm-" + UUID.randomUUID().toString().substring(0, 16));
        long category = jdbc.queryForObject("INSERT INTO categories(name) VALUES (?) RETURNING id", Long.class, "Synthetic-" + UUID.randomUUID());
        return jdbc.queryForObject("""
                INSERT INTO bookings(customer_id,helper_id,category_id,booking_type,status,address_text,service_location,
                estimated_hours,hourly_rate_snapshot,minimum_hours_snapshot,commission_percent_snapshot,estimate_amount)
                VALUES (?,?,?,'INSTANT',?::booking_status,'Synthetic test address',ST_SetSRID(ST_MakePoint(85,20),4326)::geography,2,300,1,10,600) RETURNING id
                """, Long.class, customer, helper, category, status);
    }

    private void bill(long booking, String at, int subtotal, int commission) {
        jdbc.update("""
                INSERT INTO billing_records(booking_id,actual_minutes,billable_minutes,hourly_rate_snapshot,minimum_hours_snapshot,
                subtotal_amount,commission_percent_snapshot,commission_amount,total_amount,calculated_at)
                VALUES (?,120,120,300,1,?,10,?,?,?)
                """, booking, subtotal, commission, subtotal, OffsetDateTime.parse(at));
    }

    private void cleanupCommitted(long id) {
        jdbc.update("DELETE FROM audit_logs WHERE actor_user_id=?", id);
        jdbc.update("DELETE FROM helper_locations WHERE helper_id=?", id);
        jdbc.update("DELETE FROM kyc_documents WHERE helper_id=?", id);
        jdbc.update("DELETE FROM helper_kyc_applications WHERE helper_id=?", id);
        jdbc.update("DELETE FROM helper_profiles WHERE user_id=?", id);
        jdbc.update("DELETE FROM users WHERE id=?", id);
    }

    private String locationJson(double latitude, double longitude, Instant captured) {
        return "{\"latitude\":" + latitude + ",\"longitude\":" + longitude + ",\"accuracy_meters\":5,\"captured_at\":\"" + captured + "\"}";
    }
    private MockHttpServletRequestBuilder as(MockHttpServletRequestBuilder request, long id, String role) {
        return request.header("Authorization", "Bearer " + token(Long.toString(id), role, Instant.now().plusSeconds(300)));
    }
    private String token(String subject, String role, Instant expiry) {
        var claims = JwtClaimsSet.builder().issuer(issuer).audience(List.of(audience)).subject(subject)
                .issuedAt(Instant.now().minusSeconds(300)).expiresAt(expiry).claim("token_type", "access").claim("roles", List.of(role)).build();
        return encoder.encode(JwtEncoderParameters.from(JwsHeader.with(MacAlgorithm.HS256).build(), claims)).getTokenValue();
    }
    private JwtAuthenticationToken auth(long id) {
        var jwt = Jwt.withTokenValue("synthetic-test-only").header("alg", "HS256").subject(Long.toString(id)).build();
        return new JwtAuthenticationToken(jwt, List.of(new SimpleGrantedAuthority("ROLE_HELPER")));
    }
}
