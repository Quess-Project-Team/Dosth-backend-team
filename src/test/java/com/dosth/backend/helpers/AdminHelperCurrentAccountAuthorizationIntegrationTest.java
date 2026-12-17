package com.dosth.backend.helpers;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.dosth.backend.kyc.KycFixtures;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.persistence.EntityManager;
import java.time.Instant;
import java.util.List;
import java.util.stream.StreamSupport;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

/** Real signed JWTs and database accounts; all fixture changes roll back with each test. */
@SpringBootTest
@AutoConfigureMockMvc
@Transactional
class AdminHelperCurrentAccountAuthorizationIntegrationTest {
    private static final String BASE = "/api/v1/admin/helpers";
    @Autowired private MockMvc mvc;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private JwtEncoder encoder;
    @Autowired private ObjectMapper json;
    @Autowired private EntityManager entityManager;
    @Value("${jwt.issuer}") private String issuer;
    @Value("${jwt.audience}") private String audience;
    private HelperDirectoryFixtures.Fixture helpers;

    @BeforeEach
    void fixtures() {
        helpers = HelperDirectoryFixtures.insert(jdbc);
    }

    @Test
    void activeAdminRetainsDirectoryEnvelopeOrderingAndDetailContract() throws Exception {
        String token = token(Long.toString(KycFixtures.user(jdbc, "ADMIN", "ACTIVE")), "ADMIN", false);
        JsonNode directory = json.readTree(mvc.perform(get(BASE).header("Authorization", token))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        assertThat(directory.size()).isEqualTo(1);
        assertThat(directory.path("data").isArray()).isTrue();
        var fixtureIds = StreamSupport.stream(directory.path("data").spliterator(), false)
                .filter(row -> row.path("full_name").asText().startsWith(helpers.marker()))
                .map(row -> row.path("user_id").asLong()).toList();
        assertThat(fixtureIds).containsExactly(helpers.approvedId(), helpers.pendingId(),
                helpers.rejectedId(), helpers.suspendedId());
        JsonNode detail = json.readTree(mvc.perform(get(detailPath()).header("Authorization", token))
                .andExpect(status().isOk()).andExpect(jsonPath("$.user_id").value(helpers.pendingId()))
                .andExpect(jsonPath("$.approval_status").value("PENDING_APPROVAL"))
                .andExpect(jsonPath("$.account_status").value("ACTIVE"))
                .andReturn().getResponse().getContentAsString());
        assertThat(detail.size()).isEqualTo(15);
        assertThat(StreamSupport.stream(directory.path("data").spliterator(), false)
                .filter(row -> row.path("user_id").asLong() == helpers.pendingId()).findFirst().orElseThrow())
                .isEqualTo(detail);

        // This API currently returns the complete directory, without server pagination/filter parameters.
        JsonNode withUnrecognizedParameters = json.readTree(mvc.perform(get(BASE)
                        .param("page", "1").param("size", "1").param("status", "REJECTED")
                        .header("Authorization", token))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        assertThat(withUnrecognizedParameters).isEqualTo(directory);
    }

    @ParameterizedTest
    @ValueSource(strings = {"SUSPENDED", "DEACTIVATED"})
    void previouslyValidAdminTokenLosesBothReadsWhenAccountIsRestricted(String accountStatus) throws Exception {
        long admin = KycFixtures.user(jdbc, "ADMIN", "ACTIVE");
        String token = token(Long.toString(admin), "ADMIN", false);
        assertReadable(token);
        jdbc.update("UPDATE users SET status=CAST(? AS user_status) WHERE id=?", accountStatus, admin);
        // MockMvc shares this test's transaction; a real subsequent HTTP request has a fresh persistence context.
        entityManager.clear();
        assertUnauthorizedAccountInactive(token);
    }

    @ParameterizedTest
    @ValueSource(strings = {"CUSTOMER", "HELPER"})
    void jwtAdminRoleCannotOverrideChangedDatabaseRole(String newRole) throws Exception {
        long admin = KycFixtures.user(jdbc, "ADMIN", "ACTIVE");
        String token = token(Long.toString(admin), "ADMIN", false);
        assertReadable(token);
        jdbc.update("UPDATE users SET role=CAST(? AS user_role) WHERE id=?", newRole, admin);
        entityManager.clear();
        assertForbidden(token);
    }

    @Test
    void deletedAdministratorCannotUsePreviouslyValidToken() throws Exception {
        long admin = KycFixtures.user(jdbc, "ADMIN", "ACTIVE");
        String token = token(Long.toString(admin), "ADMIN", false);
        assertReadable(token);
        jdbc.update("DELETE FROM users WHERE id=?", admin);
        entityManager.clear();
        assertForbidden(token);
    }

    @ParameterizedTest
    @ValueSource(strings = {"not-a-number", "0", "-1", "9223372036854775807", "9223372036854775808"})
    void signedTokenWithInvalidOrMissingDatabaseIdentityIsForbidden(String subject) throws Exception {
        assertForbidden(token(subject, "ADMIN", false));
    }

    @Test
    void signedTokenWithoutSubjectIsForbidden() throws Exception {
        assertForbidden(token(null, "ADMIN", false));
    }

    @ParameterizedTest
    @ValueSource(strings = {"CUSTOMER", "HELPER"})
    void otherRolesCannotReadDirectoryOrDetails(String role) throws Exception {
        assertForbidden(token(Long.toString(KycFixtures.user(jdbc, role, "ACTIVE")), role, false));
    }

    @Test
    void missingMalformedAndExpiredAuthenticationAreUnauthorized() throws Exception {
        String expired = token(Long.toString(KycFixtures.user(jdbc, "ADMIN", "ACTIVE")), "ADMIN", true);
        for (String path : List.of(BASE, detailPath())) {
            mvc.perform(get(path)).andExpect(status().isUnauthorized());
            mvc.perform(get(path).header("Authorization", "Bearer malformed"))
                    .andExpect(status().isUnauthorized());
            mvc.perform(get(path).header("Authorization", expired))
                    .andExpect(status().isUnauthorized());
        }
    }

    @Test
    void accountAuthorizationPrecedesProtectedHelperLookupAndIdValidation() throws Exception {
        String token = token(Long.toString(KycFixtures.user(jdbc, "ADMIN", "DEACTIVATED")), "ADMIN", false);
        for (String id : List.of("not-a-helper", "9223372036854775807")) {
            mvc.perform(get(BASE + "/" + id).header("Authorization", token))
                    .andExpect(status().isUnauthorized())
                    .andExpect(jsonPath("$.code").value("ACCOUNT_INACTIVE"));
        }
    }

    private void assertReadable(String token) throws Exception {
        for (String path : List.of(BASE, detailPath())) {
            mvc.perform(get(path).header("Authorization", token)).andExpect(status().isOk());
        }
    }

    private void assertForbidden(String token) throws Exception {
        for (String path : List.of(BASE, detailPath())) {
            mvc.perform(get(path).header("Authorization", token))
                    .andExpect(status().isForbidden());
        }
    }

    private void assertUnauthorizedAccountInactive(String token) throws Exception {
        for (String path : List.of(BASE, detailPath())) {
            mvc.perform(get(path).header("Authorization", token))
                    .andExpect(status().isUnauthorized())
                    .andExpect(jsonPath("$.code").value("ACCOUNT_INACTIVE"));
        }
    }

    private String detailPath() {
        return BASE + "/" + helpers.pendingId();
    }

    private String token(String subject, String role, boolean expired) {
        Instant now = Instant.now();
        var claims = JwtClaimsSet.builder().issuer(issuer).audience(List.of(audience))
                .issuedAt(expired ? now.minusSeconds(600) : now)
                .expiresAt(expired ? now.minusSeconds(120) : now.plusSeconds(300))
                .claim("token_type", "access").claim("roles", List.of(role));
        if (subject != null) {
            claims.subject(subject);
        }
        return "Bearer " + encoder.encode(JwtEncoderParameters.from(
                JwsHeader.with(MacAlgorithm.HS256).build(), claims.build())).getTokenValue();
    }
}
