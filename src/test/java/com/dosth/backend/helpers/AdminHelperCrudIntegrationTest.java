package com.dosth.backend.helpers;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

@SpringBootTest
@AutoConfigureMockMvc
@Transactional
class AdminHelperCrudIntegrationTest {

    @Autowired private MockMvc mockMvc;
    @Autowired private JdbcTemplate jdbcTemplate;
    @Autowired private JwtEncoder jwtEncoder;
    @Autowired private ObjectMapper objectMapper;
    @Value("${jwt.issuer}") private String issuer;
    @Value("${jwt.audience}") private String audience;

    @Test
    void detailReturnsStoredHelperAndRejectsUnknownOrInvalidIds() throws Exception {
        var fixture = HelperDirectoryFixtures.insert(jdbcTemplate);
        String admin = adminToken();

        mockMvc.perform(get(url(fixture.approvedId())).header("Authorization", admin))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.user_id").value(fixture.approvedId()))
                .andExpect(jsonPath("$.full_name").value(fixture.marker() + "-approved"))
                .andExpect(jsonPath("$.approval_status").value("APPROVED"));
        mockMvc.perform(get(url(fixture.wrongRoleId())).header("Authorization", admin))
                .andExpect(status().isNotFound());
        mockMvc.perform(get(url(Long.MAX_VALUE)).header("Authorization", admin))
                .andExpect(status().isNotFound());
        mockMvc.perform(get(url("abc")).header("Authorization", admin))
                .andExpect(status().isBadRequest());
        mockMvc.perform(get(url(0)).header("Authorization", admin))
                .andExpect(status().isBadRequest());
    }

    @Test
    void patchUpdatesOnlyEditableFieldsAndRecordsActor() throws Exception {
        var fixture = HelperDirectoryFixtures.insert(jdbcTemplate);
        Long adminId = insertUser("ADMIN", "ACTIVE");
        String admin = bearer(adminId, "ADMIN");
        Long helperId = fixture.pendingId();
        String originalApproval = queryString("SELECT approval_status::text FROM helper_profiles WHERE user_id = ?", helperId);
        String originalPhone = queryString("SELECT phone FROM users WHERE id = ?", helperId);
        Instant originalUpdated = jdbcTemplate.queryForObject(
                "SELECT updated_at FROM helper_profiles WHERE user_id = ?",
                OffsetDateTime.class, helperId).toInstant();
        jdbcTemplate.update("""
                INSERT INTO kyc_documents (helper_id, document_type, object_key)
                VALUES (?, 'ID', 'test/kyc/unchanged')
                """, helperId);

        jdbcTemplate.update("UPDATE helper_profiles SET photo_object_key = 'helpers/preserved.png' WHERE user_id = ?", helperId);
        mockMvc.perform(patch(url(helperId)).header("Authorization", admin)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"full_name\":\"  Updated Helper  \"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.full_name").value("Updated Helper"))
                .andExpect(jsonPath("$.photo_object_key").value("helpers/preserved.png"));
        mockMvc.perform(patch(url(helperId)).header("Authorization", admin)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"full_name\":\"Updated Helper\",\"photo_object_key\":\"helpers/photo.png\"}"))
                .andExpect(status().isBadRequest());
        mockMvc.perform(patch(url(helperId)).header("Authorization", admin)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"photo_object_key\":null}"))
                .andExpect(status().isBadRequest());

        assertThat(queryString("SELECT full_name FROM helper_profiles WHERE user_id = ?", helperId))
                .isEqualTo("Updated Helper");
        assertThat(queryString("SELECT photo_object_key FROM helper_profiles WHERE user_id = ?", helperId))
                .isEqualTo("helpers/preserved.png");
        assertThat(queryString("SELECT approval_status::text FROM helper_profiles WHERE user_id = ?", helperId))
                .isEqualTo(originalApproval);
        assertThat(queryString("SELECT phone FROM users WHERE id = ?", helperId))
                .isEqualTo(originalPhone);
        assertThat(jdbcTemplate.queryForObject(
                "SELECT updated_at FROM helper_profiles WHERE user_id = ?",
                OffsetDateTime.class, helperId).toInstant())
                .isAfter(originalUpdated);
        assertThat(jdbcTemplate.queryForObject("SELECT rating_count FROM helper_profiles WHERE user_id = ?",
                Integer.class, helperId)).isZero();
        assertThat(jdbcTemplate.queryForObject("SELECT count(*) FROM kyc_documents WHERE helper_id = ?",
                Integer.class, helperId)).isEqualTo(1);
        assertThat(jdbcTemplate.queryForObject("""
                SELECT count(*) FROM audit_logs
                WHERE actor_user_id = ? AND action = 'HELPER_PROFILE_UPDATED'
                  AND entity_type = 'HELPER' AND entity_id = ?
                """, Integer.class, adminId, helperId)).isEqualTo(1);
    }

    @Test
    void patchRejectsInvalidAndProtectedFieldsWithoutMutation() throws Exception {
        var fixture = HelperDirectoryFixtures.insert(jdbcTemplate);
        Long helperId = fixture.pendingId();
        String admin = adminToken();
        for (String body : List.of("{}", "{\"full_name\":null}",
                "{\"full_name\":\"   \"}", "{\"full_name\":7}",
                "{\"photo_object_key\":\"  \"}",
                "{\"approval_status\":\"APPROVED\"}",
                "{\"full_name\":\"Safe\",\"phone\":\"+919999999999\"}")) {
            mockMvc.perform(patch(url(helperId)).header("Authorization", admin)
                            .contentType(MediaType.APPLICATION_JSON).content(body))
                    .andExpect(status().isBadRequest());
        }
        mockMvc.perform(patch(url(helperId)).header("Authorization", admin)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"full_name\":\"" + "x".repeat(151) + "\"}"))
                .andExpect(status().isBadRequest());
        mockMvc.perform(patch(url(helperId)).header("Authorization", admin)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"photo_object_key\":\"" + "x".repeat(501) + "\"}"))
                .andExpect(status().isBadRequest());
        assertThat(queryString("SELECT full_name FROM helper_profiles WHERE user_id = ?", helperId))
                .isEqualTo(fixture.marker() + "-pending");
        assertThat(jdbcTemplate.queryForObject("SELECT count(*) FROM audit_logs WHERE entity_id = ?",
                Integer.class, helperId)).isZero();
    }

    @Test
    void deactivationBlocksActiveBookingsThenPreservesHistoryAndDirectory() throws Exception {
        var fixture = HelperDirectoryFixtures.insert(jdbcTemplate);
        Long helperId = fixture.pendingId();
        Long adminId = insertUser("ADMIN", "ACTIVE");
        String admin = bearer(adminId, "ADMIN");
        Long bookingId = insertBooking(helperId, "ASSIGNED");
        jdbcTemplate.update("""
                INSERT INTO kyc_documents (helper_id, document_type, object_key)
                VALUES (?, 'ID', 'test/kyc/object')
                """, helperId);

        for (String activeStatus : List.of("SEARCHING", "ASSIGNED", "EN_ROUTE", "STARTED")) {
            jdbcTemplate.update("UPDATE bookings SET status = CAST(? AS booking_status) WHERE id = ?",
                    activeStatus, bookingId);
            mockMvc.perform(delete(url(helperId)).header("Authorization", admin))
                    .andExpect(status().isConflict());
        }
        assertThat(queryString("SELECT status::text FROM users WHERE id = ?", helperId))
                .isEqualTo("ACTIVE");
        mockMvc.perform(get(url(helperId)).header("Authorization", admin))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.account_status").value("ACTIVE"))
                .andExpect(jsonPath("$.approval_status").value("PENDING_APPROVAL"));
        assertThat(jdbcTemplate.queryForObject("SELECT count(*) FROM audit_logs WHERE entity_id = ?",
                Integer.class, helperId)).isZero();

        jdbcTemplate.update("UPDATE bookings SET status = 'COMPLETED' WHERE id = ?", bookingId);
        mockMvc.perform(delete(url(helperId)).header("Authorization", admin))
                .andExpect(status().isNoContent());
        mockMvc.perform(delete(url(helperId)).header("Authorization", admin))
                .andExpect(status().isNoContent());

        assertThat(queryString("SELECT status::text FROM users WHERE id = ?", helperId))
                .isEqualTo("DEACTIVATED");
        assertThat(queryString("SELECT approval_status::text FROM helper_profiles WHERE user_id = ?", helperId))
                .isEqualTo("PENDING_APPROVAL");
        assertThat(jdbcTemplate.queryForObject("SELECT count(*) FROM bookings WHERE id = ?",
                Integer.class, bookingId)).isEqualTo(1);
        assertThat(jdbcTemplate.queryForObject("SELECT count(*) FROM kyc_documents WHERE helper_id = ?",
                Integer.class, helperId)).isEqualTo(1);
        assertThat(jdbcTemplate.queryForObject("""
                SELECT count(*) FROM audit_logs WHERE actor_user_id = ?
                AND action = 'HELPER_DEACTIVATED' AND entity_id = ?
                """, Integer.class, adminId, helperId)).isEqualTo(1);

        String directory = mockMvc.perform(get("/api/v1/admin/helpers")
                        .header("Authorization", admin))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        JsonNode rows = objectMapper.readTree(directory).path("data");
        assertThat(rows.findValuesAsText("full_name"))
                .contains(fixture.marker() + "-pending");
        JsonNode deactivated = java.util.stream.StreamSupport.stream(rows.spliterator(), false)
                .filter(row -> row.path("user_id").asLong() == helperId).findFirst().orElseThrow();
        assertThat(deactivated.path("account_status").asText()).isEqualTo("DEACTIVATED");
        assertThat(deactivated.path("approval_status").asText()).isEqualTo("PENDING_APPROVAL");
        mockMvc.perform(get(url(helperId)).header("Authorization", admin))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.account_status").value("DEACTIVATED"))
                .andExpect(jsonPath("$.approval_status").value("PENDING_APPROVAL"));
    }

    @Test
    void profileEditsCannotReactivateAnAccountOrChangeItsApproval() throws Exception {
        var fixture = HelperDirectoryFixtures.insert(jdbcTemplate);
        long helperId = fixture.pendingId();
        String admin = adminToken();
        jdbcTemplate.update("UPDATE users SET status = 'DEACTIVATED' WHERE id = ?", helperId);

        mockMvc.perform(patch(url(helperId)).header("Authorization", admin)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"account_status\":\"ACTIVE\"}"))
                .andExpect(status().isBadRequest());
        assertThat(jdbcTemplate.queryForObject("SELECT count(*) FROM audit_logs WHERE entity_id = ?",
                Integer.class, helperId)).isZero();

        mockMvc.perform(patch(url(helperId)).header("Authorization", admin)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"full_name\":\"Updated inactive Helper\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.account_status").value("DEACTIVATED"))
                .andExpect(jsonPath("$.approval_status").value("PENDING_APPROVAL"));
        assertThat(queryString("SELECT status::text FROM users WHERE id = ?", helperId))
                .isEqualTo("DEACTIVATED");
        assertThat(queryString("SELECT approval_status::text FROM helper_profiles WHERE user_id = ?", helperId))
                .isEqualTo("PENDING_APPROVAL");
    }

    @Test
    void mutationsRequireCurrentActiveAdminAndAdminAuthority() throws Exception {
        var fixture = HelperDirectoryFixtures.insert(jdbcTemplate);
        Long helperId = fixture.pendingId();
        Long suspendedAdmin = insertUser("ADMIN", "SUSPENDED");
        String suspendedToken = bearer(suspendedAdmin, "ADMIN");
        mockMvc.perform(delete(url(helperId)).header("Authorization", suspendedToken))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("ACCOUNT_INACTIVE"));
        mockMvc.perform(patch(url(helperId)).header("Authorization", suspendedToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"full_name\":\"Changed\"}"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("ACCOUNT_INACTIVE"));

        String ghostToken = bearer(Long.MAX_VALUE, "ADMIN");
        mockMvc.perform(delete(url(helperId)).header("Authorization", ghostToken))
                .andExpect(status().isForbidden());
        mockMvc.perform(patch(url(helperId)).header("Authorization", ghostToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"full_name\":\"Changed\"}"))
                .andExpect(status().isForbidden());
        mockMvc.perform(delete(url(helperId))).andExpect(status().isUnauthorized());
        mockMvc.perform(delete(url(helperId))
                        .header("Authorization", bearer(helperId, "HELPER")))
                .andExpect(status().isForbidden());
        mockMvc.perform(patch(url(helperId)).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"full_name\":\"Changed\"}"))
                .andExpect(status().isUnauthorized());
        mockMvc.perform(post("/api/v1/admin/helpers")
                        .header("Authorization", adminToken()))
                .andExpect(status().isMethodNotAllowed());
        String admin = adminToken();
        mockMvc.perform(delete(url(Long.MAX_VALUE)).header("Authorization", admin))
                .andExpect(status().isNotFound());
        mockMvc.perform(patch(url(Long.MAX_VALUE)).header("Authorization", admin)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"full_name\":\"Changed\"}"))
                .andExpect(status().isNotFound());
        assertThat(queryString("SELECT status::text FROM users WHERE id = ?", helperId))
                .isEqualTo("ACTIVE");
    }

    private String url(Object id) {
        return "/api/v1/admin/helpers/" + id;
    }

    private String adminToken() {
        return bearer(insertUser("ADMIN", "ACTIVE"), "ADMIN");
    }

    private String bearer(Long subject, String role) {
        Instant now = Instant.now();
        JwtClaimsSet claims = JwtClaimsSet.builder().issuer(issuer)
                .subject(subject.toString()).audience(List.of(audience))
                .issuedAt(now).expiresAt(now.plusSeconds(900))
                .claim("token_type", "access").claim("roles", List.of(role)).build();
        String token = jwtEncoder.encode(JwtEncoderParameters.from(
                JwsHeader.with(MacAlgorithm.HS256).build(), claims)).getTokenValue();
        return "Bearer " + token;
    }

    private Long insertUser(String role, String status) {
        String phone = "+91" + ThreadLocalRandom.current().nextLong(1_000_000_000L, 10_000_000_000L);
        return jdbcTemplate.queryForObject("""
                INSERT INTO users (phone, role, status)
                VALUES (?, CAST(? AS user_role), CAST(? AS user_status))
                RETURNING id
                """, Long.class, phone, role, status);
    }

    private Long insertBooking(Long helperId, String status) {
        Long customerId = insertUser("CUSTOMER", "ACTIVE");
        Long categoryId = jdbcTemplate.queryForObject("""
                INSERT INTO categories (name) VALUES (?) RETURNING id
                """, Long.class, "fixture-" + UUID.randomUUID());
        return jdbcTemplate.queryForObject("""
                INSERT INTO bookings (
                    customer_id, helper_id, category_id, booking_type, status,
                    address_text, service_location, estimated_hours,
                    hourly_rate_snapshot, minimum_hours_snapshot,
                    commission_percent_snapshot, estimate_amount
                ) VALUES (?, ?, ?, 'INSTANT', CAST(? AS booking_status),
                    'Test address', ST_SetSRID(ST_MakePoint(85, 20), 4326)::geography,
                    1, 100, 1, 10, 100)
                RETURNING id
                """, Long.class, customerId, helperId, categoryId, status);
    }

    private String queryString(String sql, Long id) {
        return jdbcTemplate.queryForObject(sql, String.class, id);
    }
}
