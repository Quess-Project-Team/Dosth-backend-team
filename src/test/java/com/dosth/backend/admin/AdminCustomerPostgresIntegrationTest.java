package com.dosth.backend.admin;

import com.dosth.backend.kyc.KycFixtures;
import jakarta.persistence.EntityManager;
import java.time.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.*;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.oauth2.jwt.*;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@AutoConfigureMockMvc
@Transactional
class AdminCustomerPostgresIntegrationTest {
    @Autowired JdbcTemplate jdbc;
    @Autowired EntityManager entityManager;
    @Autowired MockMvc mvc;
    @Autowired JwtEncoder encoder;
    @Value("${jwt.issuer}") String issuer;
    @Value("${jwt.audience}") String audience;

    private String tokenFor(String subject, List<String> roles) {
        var claims = JwtClaimsSet.builder()
                .issuer(issuer)
                .audience(List.of(audience))
                .subject(subject)
                .issuedAt(Instant.now())
                .expiresAt(Instant.now().plusSeconds(300))
                .claim("token_type", "access")
                .claim("roles", roles)
                .build();
        return encoder.encode(JwtEncoderParameters.from(JwsHeader.with(MacAlgorithm.HS256).build(), claims))
                .getTokenValue();
    }

    @Test void nativeProjectionPreservesInstantAndReturnsUtcWithoutChangingContract()throws Exception{
        long customer=KycFixtures.user(jdbc,"CUSTOMER","ACTIVE");
        long admin=KycFixtures.user(jdbc,"ADMIN","ACTIVE");
        String name="Synthetic Projection "+UUID.randomUUID();
        jdbc.update("INSERT INTO customer_profiles(user_id,full_name) VALUES (?,?)",customer,name);
        jdbc.update("UPDATE users SET created_at=? WHERE id=?",OffsetDateTime.parse("2026-01-02T08:34:05+05:30"),customer);
        var claims=JwtClaimsSet.builder().issuer(issuer).audience(List.of(audience)).subject(Long.toString(admin))
            .issuedAt(Instant.now()).expiresAt(Instant.now().plusSeconds(300)).claim("token_type","access")
            .claim("roles",List.of("ADMIN")).build();
        String token=encoder.encode(JwtEncoderParameters.from(JwsHeader.with(MacAlgorithm.HS256).build(),claims)).getTokenValue();
        mvc.perform(get("/api/v1/admin/customers").param("search",name).param("status","ACTIVE")
                .param("page","0").param("size","10").param("sortBy","createdAt").param("direction","DESC")
                .header("Authorization","Bearer "+token))
            .andExpect(status().isOk()).andExpect(jsonPath("$.content.length()").value(1))
            .andExpect(jsonPath("$.content[0].id").value(customer))
            .andExpect(jsonPath("$.content[0].fullName").value(name))
            .andExpect(jsonPath("$.content[0].registeredAt").value("2026-01-02T03:04:05Z"))
            .andExpect(jsonPath("$.totalElements").value(1)).andExpect(jsonPath("$.page").value(0))
            .andExpect(jsonPath("$.size").value(10));
    }

    @Test
    void patchCustomerProfileEditIsRemovedAndPreservesDatabase() throws Exception {
        long customer = KycFixtures.user(jdbc, "CUSTOMER", "ACTIVE");
        long admin = KycFixtures.user(jdbc, "ADMIN", "ACTIVE");
        jdbc.update("INSERT INTO customer_profiles(user_id,full_name,email) VALUES (?,?,?)",
                customer, "Initial Name", "initial@example.com");
        String token = tokenFor(Long.toString(admin), List.of("ADMIN"));

        mvc.perform(patch("/api/v1/admin/customers/{id}", customer)
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"fullName\":\"Updated Customer Name\"}"))
                .andExpect(status().isMethodNotAllowed());

        entityManager.flush();

        String storedName = jdbc.queryForObject(
                "SELECT full_name FROM customer_profiles WHERE user_id = ?", String.class, customer);
        Integer auditCount = jdbc.queryForObject(
                "SELECT COUNT(*) FROM audit_logs WHERE actor_user_id = ? AND entity_id = ?",
                Integer.class, admin, customer);
        assertThat(storedName).isEqualTo("Initial Name");
        assertThat(auditCount).isZero();

        mvc.perform(get("/api/v1/admin/customers/{id}", customer)
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.fullName").value("Initial Name"))
                .andExpect(jsonPath("$.email").value("initial@example.com"));
    }

    @Test
    void patchCustomerStatusAndUnblockPersistPostgresEnumColumns() throws Exception {
        long customer = KycFixtures.user(jdbc, "CUSTOMER", "ACTIVE");
        long admin = KycFixtures.user(jdbc, "ADMIN", "ACTIVE");
        String token = tokenFor(Long.toString(admin), List.of("ADMIN"));

        mvc.perform(patch("/api/v1/admin/customers/{id}/status", customer)
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":\"SUSPENDED\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("BLOCKED"));
        entityManager.flush();

        String suspendedStatus = jdbc.queryForObject(
                "SELECT status::text FROM users WHERE id = ?", String.class, customer);
        assertThat(suspendedStatus).isEqualTo("SUSPENDED");

        mvc.perform(patch("/api/v1/admin/customers/{id}/unblock", customer)
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("ACTIVE"));
        entityManager.flush();

        String activeStatus = jdbc.queryForObject(
                "SELECT status::text FROM users WHERE id = ?", String.class, customer);
        assertThat(activeStatus).isEqualTo("ACTIVE");
    }

    @Test
    void patchCustomerRejectsUnauthorizedAccessBeforeMethodCheck() throws Exception {
        long customer = KycFixtures.user(jdbc, "CUSTOMER", "ACTIVE");
        String customerToken = tokenFor(Long.toString(customer), List.of("CUSTOMER"));
        String badSubjectToken = tokenFor("not-a-number", List.of("ADMIN"));

        mvc.perform(patch("/api/v1/admin/customers/{id}", customer)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"fullName\":\"No Auth\"}"))
                .andExpect(status().isUnauthorized());

        mvc.perform(patch("/api/v1/admin/customers/{id}", customer)
                        .header("Authorization", "Bearer " + customerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"fullName\":\"Wrong Role\"}"))
                .andExpect(status().isForbidden());

        mvc.perform(patch("/api/v1/admin/customers/{id}", customer)
                        .header("Authorization", "Bearer " + badSubjectToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"fullName\":\"Bad Subject\"}"))
                .andExpect(status().isMethodNotAllowed());

        mvc.perform(patch("/api/v1/admin/customers/{id}/status", customer)
                        .header("Authorization", "Bearer " + badSubjectToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":\"SUSPENDED\"}"))
                .andExpect(status().isUnauthorized());
    }
}
