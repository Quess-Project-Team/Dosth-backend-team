package com.dosth.backend.admin;

import com.dosth.backend.kyc.KycFixtures;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.persistence.EntityManager;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Synthetic fixtures roll back with each test; no cleanup SQL or schema changes are required. */
@SpringBootTest
@AutoConfigureMockMvc
@Transactional
@EnabledIfEnvironmentVariable(named = "DOSTH_HELPER_MOBILE_TEST_URL",
        matches = "jdbc:postgresql://127\\.0\\.0\\.1:[0-9]+/dosth_helper_mobile_test_[a-z0-9_]+")
abstract class AdminCustomerNamePersistenceTestSupport {
    @DynamicPropertySource
    static void isolatedDatabase(DynamicPropertyRegistry registry) {
        String url = System.getenv("DOSTH_HELPER_MOBILE_TEST_URL");
        if (url == null || !url.matches("jdbc:postgresql://127\\.0\\.0\\.1:[0-9]+/dosth_helper_mobile_test_[a-z0-9_]+")) {
            throw new IllegalStateException("An explicit isolated test database is required");
        }
        registry.add("spring.datasource.url", () -> url);
        registry.add("spring.flyway.enabled", () -> false);
        registry.add("spring.jpa.hibernate.ddl-auto", () -> "none");
        registry.add("spring.sql.init.mode", () -> "never");
    }

    @Autowired protected JdbcTemplate jdbc;
    @Autowired protected MockMvc mvc;
    @Autowired protected ObjectMapper json;
    @Autowired protected EntityManager entityManager;
    @Autowired private JwtEncoder encoder;
    @Value("${jwt.issuer}") private String issuer;
    @Value("${jwt.audience}") private String audience;
    protected long customerId;
    protected long adminId;
    protected String token;

    @BeforeEach
    void seedIsolatedCustomer() {
        String url = System.getenv("DOSTH_HELPER_MOBILE_TEST_URL");
        assertThat(jdbc.queryForObject("SELECT current_database()", String.class))
                .isEqualTo(url.substring(url.lastIndexOf('/') + 1));
        customerId = KycFixtures.user(jdbc, "CUSTOMER", "ACTIVE");
        adminId = KycFixtures.user(jdbc, "ADMIN", "ACTIVE");
        jdbc.update("INSERT INTO customer_profiles(user_id,full_name,email) VALUES (?,?,?)",
                customerId, "Original Customer", "name-" + customerId + "@example.invalid");
        token = AdminTestSupport.generateToken(encoder, issuer, audience, adminId, "ADMIN");
    }

    protected Map<String, Object> storedCustomer() {
        return jdbc.queryForMap("""
                SELECT cp.full_name, cp.email, cp.updated_at AS profile_updated_at,
                       u.phone, u.status::text AS status, u.updated_at AS user_updated_at
                FROM customer_profiles cp JOIN users u ON u.id=cp.user_id WHERE u.id=?
                """, customerId);
    }

    protected long auditCount() {
        return jdbc.queryForObject("SELECT count(*) FROM audit_logs WHERE actor_user_id=? AND entity_id=?",
                Long.class, adminId, customerId);
    }

    protected void assertRejectedNameLeavesDatabaseUntouched(String name) throws Exception {
        Map<String, Object> before = storedCustomer();
        long auditsBefore = auditCount();
        var result = mvc.perform(patch("/api/v1/admin/customers/{id}", customerId)
                .header("Authorization", "Bearer " + token).contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("fullName", name,
                        "email", "changed-" + customerId + "@example.invalid",
                        "phone", "+91" + (9_000_000_000L + customerId))))).andReturn();
        entityManager.flush();
        entityManager.clear();
        Map<String, Object> after = storedCustomer();
        assertThat(result.getResponse().getStatus())
                .as("Invalid name must return 400; database full_name=%s", after.get("full_name"))
                .isEqualTo(400);
        var body = json.readTree(result.getResponse().getContentAsByteArray());
        assertThat(body.path("code").asText()).isEqualTo("VALIDATION_ERROR");
        assertThat(body.path("fieldErrors").get(0).path("field").asText()).isEqualTo("fullName");
        assertThat(after).isEqualTo(before);
        assertThat(auditCount()).isEqualTo(auditsBefore);
        mvc.perform(get("/api/v1/admin/customers/{id}", customerId)
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.fullName").value(before.get("full_name")))
                .andExpect(jsonPath("$.email").value(before.get("email")))
                .andExpect(jsonPath("$.phone").value(before.get("phone")));
    }

    protected void assertAcceptedNamePersists(String input, String expected) throws Exception {
        Map<String, Object> before = storedCustomer();
        mvc.perform(patch("/api/v1/admin/customers/{id}", customerId)
                        .header("Authorization", "Bearer " + token).contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("fullName", input))))
                .andExpect(status().isOk()).andExpect(jsonPath("$.fullName").value(expected));
        entityManager.flush();
        entityManager.clear();
        Map<String, Object> after = storedCustomer();
        assertThat(after.get("full_name")).isEqualTo(expected);
        assertThat(after.get("email")).isEqualTo(before.get("email"));
        assertThat(after.get("phone")).isEqualTo(before.get("phone"));
        assertThat(after.get("status")).isEqualTo(before.get("status"));
        assertThat(auditCount()).isEqualTo(1);
        mvc.perform(get("/api/v1/admin/customers/{id}", customerId)
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk()).andExpect(jsonPath("$.fullName").value(expected));
    }
}
