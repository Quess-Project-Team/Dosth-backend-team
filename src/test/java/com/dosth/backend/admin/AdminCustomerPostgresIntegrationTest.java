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
    void patchCustomerFullNamePersistsAndFlushesPostgresEnumColumns() throws Exception {
        long customer = KycFixtures.user(jdbc, "CUSTOMER", "ACTIVE");
        long admin = KycFixtures.user(jdbc, "ADMIN", "ACTIVE");
        jdbc.update("INSERT INTO customer_profiles(user_id,full_name) VALUES (?,?)", customer, "Initial Name");
        String token = tokenFor(Long.toString(admin), List.of("ADMIN"));

        mvc.perform(patch("/api/v1/admin/customers/{id}", customer)
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"fullName\":\"Updated Customer Name\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(customer))
                .andExpect(jsonPath("$.fullName").value("Updated Customer Name"))
                .andExpect(jsonPath("$.status").value("ACTIVE"));

        entityManager.flush();

        String storedName = jdbc.queryForObject(
                "SELECT full_name FROM customer_profiles WHERE user_id = ?", String.class, customer);
        Integer auditCount = jdbc.queryForObject(
                "SELECT COUNT(*) FROM audit_logs WHERE actor_user_id = ? AND entity_id = ?",
                Integer.class, admin, customer);
        assertThat(storedName).isEqualTo("Updated Customer Name");
        assertThat(auditCount).isEqualTo(1);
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
    void patchCustomerRejectsInvalidRequestsAndUnauthorizedAccess() throws Exception {
        long customer = KycFixtures.user(jdbc, "CUSTOMER", "ACTIVE");
        long admin = KycFixtures.user(jdbc, "ADMIN", "ACTIVE");
        String adminToken = tokenFor(Long.toString(admin), List.of("ADMIN"));
        String customerToken = tokenFor(Long.toString(customer), List.of("CUSTOMER"));
        String badSubjectToken = tokenFor("not-a-number", List.of("ADMIN"));

        mvc.perform(patch("/api/v1/admin/customers/{id}", customer)
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"fullName\":\"   \"}"))
                .andExpect(status().isBadRequest());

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
                .andExpect(status().isUnauthorized());
    }

    @Test
    void patchCustomerSupportsIndividualAndCombinedEmailAndPhoneUpdatesWithGetPersistence() throws Exception {
        long customer = KycFixtures.user(jdbc, "CUSTOMER", "ACTIVE");
        long admin = KycFixtures.user(jdbc, "ADMIN", "ACTIVE");
        jdbc.update("INSERT INTO customer_profiles(user_id,full_name,email) VALUES (?,?,?)",
                customer, "Initial Name", "initial@example.com");
        String token = tokenFor(Long.toString(admin), List.of("ADMIN"));

        // 1. Update only email
        mvc.perform(patch("/api/v1/admin/customers/{id}", customer)
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"  Updated.Email@Example.COM  \"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.fullName").value("Initial Name"))
                .andExpect(jsonPath("$.email").value("updated.email@example.com"));
        entityManager.flush();

        // 2. Update only phone
        String newPhone = "+9198765" + String.format("%05d", customer % 100000);
        mvc.perform(patch("/api/v1/admin/customers/{id}", customer)
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"phone\":\"" + newPhone + "\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.fullName").value("Initial Name"))
                .andExpect(jsonPath("$.email").value("updated.email@example.com"))
                .andExpect(jsonPath("$.phone").value(newPhone));
        entityManager.flush();

        // 3. Update all three fields simultaneously
        String finalPhone = "+9191234" + String.format("%05d", customer % 100000);
        mvc.perform(patch("/api/v1/admin/customers/{id}", customer)
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"fullName\":\"Final Name\",\"email\":\"final@example.com\",\"phone\":\"" + finalPhone + "\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.fullName").value("Final Name"))
                .andExpect(jsonPath("$.email").value("final@example.com"))
                .andExpect(jsonPath("$.phone").value(finalPhone));
        entityManager.flush();
        entityManager.clear();

        // 4. Verify via GET detail and GET list
        mvc.perform(get("/api/v1/admin/customers/{id}", customer)
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.fullName").value("Final Name"))
                .andExpect(jsonPath("$.email").value("final@example.com"))
                .andExpect(jsonPath("$.phone").value(finalPhone));

        mvc.perform(get("/api/v1/admin/customers")
                        .param("search", "final@example.com")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content.length()").value(1))
                .andExpect(jsonPath("$.content[0].fullName").value("Final Name"))
                .andExpect(jsonPath("$.content[0].email").value("final@example.com"))
                .andExpect(jsonPath("$.content[0].phone").value(finalPhone));
    }

    @Test
    void patchCustomerRejectsInvalidFormatsDuplicatesAndMissingCustomer() throws Exception {
        long customer1 = KycFixtures.user(jdbc, "CUSTOMER", "ACTIVE");
        long customer2 = KycFixtures.user(jdbc, "CUSTOMER", "ACTIVE");
        long admin = KycFixtures.user(jdbc, "ADMIN", "ACTIVE");
        String customer2Phone = "+9199887" + String.format("%05d", customer2 % 100000);
        jdbc.update("UPDATE users SET phone = ? WHERE id = ?", customer2Phone, customer2);
        jdbc.update("INSERT INTO customer_profiles(user_id,full_name,email) VALUES (?,?,?)",
                customer1, "Customer One", "one@example.com");
        jdbc.update("INSERT INTO customer_profiles(user_id,full_name,email) VALUES (?,?,?)",
                customer2, "Customer Two", "two@example.com");
        String token = tokenFor(Long.toString(admin), List.of("ADMIN"));

        // Invalid email
        mvc.perform(patch("/api/v1/admin/customers/{id}", customer1)
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"not-an-email\"}"))
                .andExpect(status().isBadRequest());

        // Invalid phone
        mvc.perform(patch("/api/v1/admin/customers/{id}", customer1)
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"phone\":\"abc\"}"))
                .andExpect(status().isBadRequest());

        // Empty payload
        mvc.perform(patch("/api/v1/admin/customers/{id}", customer1)
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isBadRequest());

        // Duplicate email -> 409 EMAIL_ALREADY_REGISTERED (case-insensitive)
        mvc.perform(patch("/api/v1/admin/customers/{id}", customer1)
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"TWO@Example.com\"}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("EMAIL_ALREADY_REGISTERED"));

        // Edit to customer's own email (exact or different case) -> 200 OK
        mvc.perform(patch("/api/v1/admin/customers/{id}", customer1)
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"ONE@Example.com\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.email").value("one@example.com"));

        // Duplicate phone -> 409
        mvc.perform(patch("/api/v1/admin/customers/{id}", customer1)
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"phone\":\"" + customer2Phone + "\"}"))
                .andExpect(status().isConflict());

        // Nonexistent customer -> 404
        mvc.perform(patch("/api/v1/admin/customers/{id}", 99999999L)
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"fullName\":\"Ghost\"}"))
                .andExpect(status().isNotFound());
    }

    @Test
    void patchCustomerEnforcesFullNameValidationAndPersistsValidSpaces() throws Exception {
        long customer = KycFixtures.user(jdbc, "CUSTOMER", "ACTIVE");
        long admin = KycFixtures.user(jdbc, "ADMIN", "ACTIVE");
        jdbc.update("INSERT INTO customer_profiles(user_id,full_name,email) VALUES (?,?,?)",
                customer, "Initial Name", "name_test_" + customer + "@example.com");
        String token = tokenFor(Long.toString(admin), List.of("ADMIN"));

        for (String invalidName : List.of("@#$%^", "12345", "John@Doe")) {
            mvc.perform(patch("/api/v1/admin/customers/{id}", customer)
                            .header("Authorization", "Bearer " + token)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"fullName\":\"" + invalidName + "\"}"))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"))
                    .andExpect(jsonPath("$.fieldErrors[0].field").value("fullName"));
        }

        mvc.perform(patch("/api/v1/admin/customers/{id}", customer)
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"fullName\":\"  Demo   Test   Customer  \"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.fullName").value("Demo Test Customer"));
        entityManager.flush();
        entityManager.clear();

        String storedName = jdbc.queryForObject(
                "SELECT full_name FROM customer_profiles WHERE user_id = ?", String.class, customer);
        assertThat(storedName).isEqualTo("Demo Test Customer");
    }

    @Test
    void patchCustomerEnforcesRegistrationPhoneValidationAndNormalization() throws Exception {
        String existingNormalizedPhone = AdminTestSupport.nextPhoneNumber();
        String existingBareIndianPhone = existingNormalizedPhone.substring(3);
        String targetNormalizedPhone = AdminTestSupport.nextPhoneNumber();
        String targetBareIndianPhone = targetNormalizedPhone.substring(3);

        long customer1 = KycFixtures.user(jdbc, "CUSTOMER", "ACTIVE");
        long customer2 = KycFixtures.user(jdbc, "CUSTOMER", "ACTIVE");
        long admin = KycFixtures.user(jdbc, "ADMIN", "ACTIVE");
        jdbc.update("UPDATE users SET phone = ? WHERE id = ?", existingNormalizedPhone, customer2);
        jdbc.update("INSERT INTO customer_profiles(user_id,full_name,email) VALUES (?,?,?)",
                customer1, "Phone Test One", "phone1_" + customer1 + "@example.com");
        jdbc.update("INSERT INTO customer_profiles(user_id,full_name,email) VALUES (?,?,?)",
                customer2, "Phone Test Two", "phone2_" + customer2 + "@example.com");
        String token = tokenFor(Long.toString(admin), List.of("ADMIN"));

        // Invalid phone formats: 9 digits, 11 digits, invalid first digit, letters, alphanumeric, symbols -> 400 VALIDATION_ERROR
        for (String invalidPhone : List.of("987654321", "98765432101", "1234567890", "abcdefghij", "98765abcde", "@#$%^&*123")) {
            mvc.perform(patch("/api/v1/admin/customers/{id}", customer1)
                            .header("Authorization", "Bearer " + token)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"phone\":\"" + invalidPhone + "\"}"))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"))
                    .andExpect(jsonPath("$.message").value("Request validation failed"))
                    .andExpect(jsonPath("$.fieldErrors[0].field").value("phone"))
                    .andExpect(jsonPath("$.fieldErrors[0].message").value("Invalid phone number format"));
        }

        // Bare 10-digit Indian phone with spaces -> 200 OK, normalized and stored as +91XXXXXXXXXX
        mvc.perform(patch("/api/v1/admin/customers/{id}", customer1)
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"phone\":\" " + targetBareIndianPhone + " \"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.phone").value(targetNormalizedPhone));
        entityManager.flush();

        String storedPhone = jdbc.queryForObject(
                "SELECT phone FROM users WHERE id = ?", String.class, customer1);
        assertThat(storedPhone).isEqualTo(targetNormalizedPhone);

        // Editing to own current phone (in +91 E.164 or bare 10-digit form) -> 200 OK
        mvc.perform(patch("/api/v1/admin/customers/{id}", customer1)
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"phone\":\"" + targetNormalizedPhone + "\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.phone").value(targetNormalizedPhone));

        // Bare 10-digit phone matching another user's +91-prefixed stored phone -> 409 CONFLICT
        mvc.perform(patch("/api/v1/admin/customers/{id}", customer1)
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"phone\":\"" + existingBareIndianPhone + "\"}"))
                .andExpect(status().isConflict());
    }
}
