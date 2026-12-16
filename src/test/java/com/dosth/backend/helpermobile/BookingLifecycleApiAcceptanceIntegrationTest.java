package com.dosth.backend.helpermobile;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.dosth.backend.service.HelperBroker;
import com.dosth.backend.service.HelperMobilePresenceStore;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.beans.factory.config.AutowireCapableBeanFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.autoconfigure.web.servlet.MockMvcPrint;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/** Real authenticated HTTP, PostgreSQL/PostGIS, Redis and RabbitMQ; synthetic isolated fixtures only. */
@AutoConfigureMockMvc(print = MockMvcPrint.NONE)
@SpringBootTest
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@EnabledIfEnvironmentVariable(named = "DOSTH_HELPER_MOBILE_TEST_URL", matches = "jdbc:postgresql://127\\.0\\.0\\.1:5432/dosth_helper_mobile_test_[a-z0-9_]+")
class BookingLifecycleApiAcceptanceIntegrationTest {
    @DynamicPropertySource static void isolated(DynamicPropertyRegistry r) {
        CustomerBookingDispatchIntegrationTest.isolated(r);
        HelperWorkflowTestMigrations.configure(r, HelperWorkflowTestMigrations.SCHEMA + "_http_acceptance");
        r.add("spring.flyway.locations", () -> "classpath:db/migration");
        r.add("helper.messaging.namespace", () -> "dosth.helper-mobile.test_http_" + HelperWorkflowTestMigrations.SCHEMA);
        r.add("spring.flyway.init-sqls", () -> List.of("CREATE EXTENSION IF NOT EXISTS postgis WITH SCHEMA public"));
        r.add("helper.workflows.fanout.enabled", () -> true);
        r.add("helper.workflows.radius-expansion", () -> 1.5);
        r.add("helper.workflows.lifecycle.enabled", () -> true);
        r.add("helper.workflows.lifecycle.policy-approved", () -> true);
        r.add("helper.workflows.lifecycle.max-reassignments", () -> 3);
        r.add("helper.workflows.lifecycle.max-search-duration", () -> "300s");
        r.add("helper.workflows.lifecycle.delay-waiver-threshold", () -> "900s");
        r.add("helper.workflows.lifecycle.arrival-radius-meters", () -> 100);
        r.add("helper.workflows.lifecycle.max-accuracy-meters", () -> 50);
        r.add("helper.workflows.lifecycle.max-location-age", () -> "60s");
        r.add("helper.workflows.lifecycle.no-show-wait", () -> "900s");
        r.add("helper.workflows.lifecycle.free-cancellation-window", () -> "120s");
        r.add("helper.workflows.lifecycle.assigned-fee", () -> 0);
        r.add("helper.workflows.lifecycle.en-route-fee", () -> 0);
        r.add("helper.workflows.lifecycle.arrived-fee", () -> 0);
    }

    @Autowired MockMvc http;
    @Autowired ObjectMapper json;
    @Autowired JdbcTemplate jdbc;
    @Autowired HelperMobilePresenceStore presence;
    @Autowired AutowireCapableBeanFactory beans;
    private final CustomerBookingDispatchIntegrationTest fixture = new CustomerBookingDispatchIntegrationTest();
    private long customer, category;
    private final List<Map<String, Object>> evidence = new ArrayList<>();

    // Reuse only synthetic fixture helpers, without inheriting its historical V1-V8 test context.
    @BeforeEach void prepareFixture() {
        beans.autowireBean(fixture);
        fixture.fixture();
        category = fixture.category;
    }

    @AfterEach void cleanFixture() { fixture.removeOwnedPresenceAndFiles(); }
    @AfterAll static void closeTopology(@Autowired HelperBroker broker) { broker.deleteTestTopology(); }

    @Test void authenticatedBookingThroughBrokerArrivalReadinessOtpAndIdempotentCompletion() throws Exception {
        String suffix = UUID.randomUUID().toString().replace("-", "").substring(0, 14);
        String customerUsername = "accept" + suffix;
        String fixturePassword = "Synthetic!Pass92";
        String phone = "8" + String.format(java.util.Locale.ROOT, "%09d", new java.security.SecureRandom().nextInt(1_000_000_000));
        JsonNode registered = call(post("/api/v1/auth/customer/register"), null,
                Map.of("username", customerUsername, "name", "Synthetic Acceptance Customer", "phone", phone,
                        "email", "accept" + suffix + "@example.invalid", "password", fixturePassword), 201);
        customer = registered.path("userId").asLong();
        assertThat(customer > 0).isTrue();
        String customerToken = call(post("/api/v1/auth/customer/login"), null,
                Map.of("username", customerUsername, "password", fixturePassword), 200).path("accessToken").asText();
        assertThat(!customerToken.isBlank()).isTrue();
        assertThat(call(get("/api/v1/categories/" + category + "/form-config"), customerToken, null, 200)
                .path("categoryId").asLong()).isEqualTo(category);
        assertThat(call(post("/api/v1/locations/validate"), customerToken,
                Map.of("latitude", 20, "longitude", 85, "addressText", "Synthetic acceptance location"), 200)
                .path("serviceable").asBoolean()).isTrue();

        long helper = fixture.onboard(), alternative = fixture.onboard();
        String helperToken = loginHelper(helper, fixturePassword);
        String alternativeToken = loginHelper(alternative, fixturePassword);
        assertThat(call(post("/api/v1/helpers/availability"), helperToken, Map.of("online", true), 200)
                .path("status").asText()).isEqualTo("ONLINE");
        Instant captured = Instant.now().truncatedTo(java.time.temporal.ChronoUnit.MILLIS);
        assertThat(call(post("/api/v1/helpers/location"), helperToken,
                Map.of("latitude", 20, "longitude", 85, "accuracy_meters", 5, "captured_at", captured.toString()), 200)
                .path("location_fresh").asBoolean()).isTrue();
        assertThat(presence.read(helper, Instant.now()).location().capturedAt()).isEqualTo(captured);
        record("redis_presence", Map.of("online", presence.read(helper, Instant.now()).online(), "measurementPreserved", true));

        JsonNode created = call(post("/api/v1/bookings"), customerToken, fixture.request(null), 201);
        long id = created.path("id").asLong();
        assertThat(created.path("status").asText()).isEqualTo("SEARCHING");
        await().atMost(Duration.ofSeconds(20)).untilAsserted(() -> {
            assertThat(jdbc.queryForObject("SELECT count(*) FROM helper_job_offers WHERE booking_id=?", Integer.class, id)).isEqualTo(2);
            assertThat(jdbc.queryForObject("SELECT count(*) FROM outbox WHERE aggregate_type='HELPER_MOBILE' AND aggregate_id=? AND event_type='dispatch.work' AND helper_consumed_at IS NOT NULL", Integer.class, id)).isPositive();
        });
        record("broker_dispatch", Map.of("consumed", true, "persistedOffers", 2));
        JsonNode offers = call(get("/api/v1/helpers/me/job-requests").param("actionableOnly", "true"), helperToken, null, 200);
        assertThat(offers.path("content").get(0).path("booking_id").asLong()).isEqualTo(id);
        String base = "/api/v1/bookings/" + id;
        JsonNode assigned = call(post(base + "/accept"), helperToken, null, 200);
        assertThat(assigned.path("status").asText()).isEqualTo("ASSIGNED");
        int generation = assigned.path("assignment_generation").asInt(-1);
        assertThat(generation).isZero();
        assertThat(jdbc.queryForObject("SELECT status FROM helper_job_offers WHERE booking_id=? AND helper_id=?", String.class, id, alternative)).isEqualTo("WITHDRAWN");
        call(post(base + "/accept"), alternativeToken, null, 409);
        assertThat(call(get(base), customerToken, null, 200).path("helper_id").asLong()).isEqualTo(helper);
        assertThat(call(post(base + "/en-route"), helperToken, null, 200).path("status").asText()).isEqualTo("EN_ROUTE");
        assertThat(call(get(base + "/tracking"), customerToken, null, 200).path("helperId").asLong()).isEqualTo(helper);
        call(post(base + "/readiness"), customerToken, Map.of("expected_generation", generation), 409);

        call(post("/api/v1/helpers/location"), helperToken,
                Map.of("latitude", 20, "longitude", 85, "accuracy_meters", 5, "captured_at", Instant.now().toString()), 200);
        JsonNode arrival = call(post(base + "/arrived"), helperToken, null, 200);
        assertThat(arrival.path("status").asText()).isEqualTo("EN_ROUTE");
        assertThat(arrival.path("display_state").asText()).isEqualTo("ARRIVED");
        assertThat(call(get(base), customerToken, null, 200).path("display_state").asText()).isEqualTo("ARRIVED");
        JsonNode ready = call(post(base + "/readiness"), customerToken, Map.of("expected_generation", generation), 200);
        String code = ready.path("code").asText();
        assertThat(code.matches("[0-9]{6}")).isTrue();
        assertThat(call(get(base + "/start-code"), customerToken, null, 200).path("code").asText().equals(code)).isTrue();
        call(get(base + "/start-code"), helperToken, null, 403);
        JsonNode started = call(post(base + "/start"), helperToken, Map.of("code", code), 200);
        assertThat(started.path("status").asText()).isEqualTo("STARTED");
        String startedAt = started.path("started_at").asText();
        assertThat(call(post(base + "/start"), helperToken, Map.of("code", code), 200).path("started_at").asText()).isEqualTo(startedAt);
        assertThat(jdbc.queryForObject("SELECT otp_verified_at=started_at AND start_otp_hash IS NULL FROM job_sessions WHERE booking_id=?", Boolean.class, id)).isTrue();
        call(post(base + "/complete"), alternativeToken, null, 404);
        JsonNode completed = call(post(base + "/complete"), helperToken, null, 200);
        assertThat(completed.path("status").asText()).isEqualTo("COMPLETED");
        assertThat(call(post(base + "/complete"), helperToken, null, 200).path("ended_at").asText()).isEqualTo(completed.path("ended_at").asText());
        assertThat(call(get(base), customerToken, null, 200).path("status").asText()).isEqualTo("COMPLETED");
        assertThat(call(get(base + "/bill"), customerToken, null, 200).path("bookingId").asLong()).isEqualTo(id);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM billing_records WHERE booking_id=?", Integer.class, id)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT released_at IS NOT NULL FROM helper_booking_reservations WHERE booking_id=?", Boolean.class, id)).isTrue();
        assertThat(jdbc.queryForObject("SELECT ended_at>=started_at FROM job_sessions WHERE booking_id=?", Boolean.class, id)).isTrue();
        assertThat(call(get("/api/v1/helpers/me/dashboard"), helperToken, null, 200).path("active_booking_count").asInt(-1)).isZero();
        call(post(base + "/start"), helperToken, Map.of("code", code), 409);
        record("completion_persistence", Map.of("oneFinalBill", true, "reservationReleased", true, "terminalState", "COMPLETED"));
    }

    private String loginHelper(long helper, String password) throws Exception {
        String username = jdbc.queryForObject("SELECT username FROM user_credentials WHERE user_id=?", String.class, helper);
        String token = call(post("/api/v1/auth/helper/login"), null, Map.of("username", username, "password", password), 200)
                .path("accessToken").asText();
        assertThat(!token.isBlank()).isTrue();
        return token;
    }

    private JsonNode call(MockHttpServletRequestBuilder request, String token, Object body, int expected) throws Exception {
        if (token != null) request.header("Authorization", "Bearer " + token);
        if (body != null) request.contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsBytes(body));
        var response = http.perform(request).andReturn();
        int actual = response.getResponse().getStatus();
        var item = new LinkedHashMap<String, Object>();
        item.put("method", response.getRequest().getMethod()); item.put("endpoint", response.getRequest().getRequestURI());
        item.put("expectedStatus", expected); item.put("actualStatus", actual);
        evidence.add(item);
        assertThat(actual == expected).as("HTTP method/path/status recorded in sanitized acceptance trace").isTrue();
        String content = response.getResponse().getContentAsString();
        JsonNode payload = content.isBlank() ? json.createObjectNode() : json.readTree(content);
        if (payload.has("status")) item.put("state", payload.path("status").asText());
        if (payload.has("assignment_generation")) item.put("assignmentGeneration", payload.path("assignment_generation").asInt());
        if (payload.has("code")) item.put("codePresent", true); // Never record the OTP/error body, credentials or JWT.
        return payload;
    }

    private void record(String step, Map<String, Object> values) {
        var item = new LinkedHashMap<String, Object>(values); item.put("step", step); evidence.add(item);
    }

    @AfterEach void writeSanitizedAcceptanceTrace() throws Exception {
        if (evidence.isEmpty()) return;
        Path trace = Path.of("target", "acceptance-evidence", "booking-http-lifecycle.json");
        Files.createDirectories(trace.getParent());
        json.writerWithDefaultPrettyPrinter().writeValue(trace.toFile(), evidence);
    }
}
