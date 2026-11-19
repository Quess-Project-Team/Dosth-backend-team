package com.dosth.backend.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpHeaders;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

@SpringBootTest
@AutoConfigureMockMvc
class AdminAuditLogIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JwtEncoder jwtEncoder;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private ObjectMapper objectMapper;

    @Value("${jwt.issuer:dosth-backend}")
    private String issuer;

    @Value("${jwt.audience:dosth-admin}")
    private String adminAudience;

    @Value("${jwt.app-audience:dosth-app}")
    private String appAudience;

    private final List<Long> createdAuditIds = new ArrayList<>();
    private final List<Long> createdUserIds = new ArrayList<>();

    private Long activeAdminId;
    private String activeAdminUsername;
    private String activeAdminToken;

    @BeforeEach
    void setUp() {
        activeAdminUsername = AdminTestSupport.nextUsername();
        activeAdminId = AdminTestSupport.createAdminUser(jdbcTemplate, activeAdminUsername, "ACTIVE");
        createdUserIds.add(activeAdminId);

        activeAdminToken = AdminTestSupport.generateToken(jwtEncoder, issuer, adminAudience, activeAdminId, "ADMIN");
    }

    @AfterEach
    void tearDown() {
        for (Long id : createdAuditIds) {
            jdbcTemplate.update("DELETE FROM audit_logs WHERE id = ?", id);
        }
        createdAuditIds.clear();

        for (Long uid : createdUserIds) {
            jdbcTemplate.update("DELETE FROM admin_credentials WHERE user_id = ?", uid);
            jdbcTemplate.update("DELETE FROM users WHERE id = ?", uid);
        }
        createdUserIds.clear();
    }

    @Test
    @DisplayName("API093 - Security Matrix: 401 unauthenticated, 403 customer, 403 helper, 200 admin")
    void securityMatrix_auditLogs() throws Exception {
        mockMvc.perform(get("/api/v1/admin/audit-logs"))
                .andExpect(status().isUnauthorized());

        String custToken = AdminTestSupport.generateToken(jwtEncoder, issuer, appAudience, 9991L, "CUSTOMER");
        mockMvc.perform(get("/api/v1/admin/audit-logs")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + custToken))
                .andExpect(status().isForbidden());

        String helperToken = AdminTestSupport.generateToken(jwtEncoder, issuer, appAudience, 9992L, "HELPER");
        mockMvc.perform(get("/api/v1/admin/audit-logs")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + helperToken))
                .andExpect(status().isForbidden());

        mockMvc.perform(get("/api/v1/admin/audit-logs")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + activeAdminToken))
                .andExpect(status().isOk());
    }

    @Test
    @DisplayName("API093 - Query audit logs with actor resolution, filtering, newest-first, and redaction verification")
    void queryAuditLogsAndRedaction() throws Exception {
        OffsetDateTime now = OffsetDateTime.now();

        // Seed 2 audit logs with secrets in metadata
        Long id1 = jdbcTemplate.queryForObject("""
                INSERT INTO audit_logs (actor_user_id, action, entity_type, entity_id, metadata, created_at)
                VALUES (?, 'TEST_ACTION_OLDER', 'test_entity', 101,
                        CAST('{"secretToken": "raw_secret_xyz", "safeNote": "safe1", "phone": "+919876543210"}' AS jsonb), ?)
                RETURNING id
                """, Long.class, activeAdminId, now.minusMinutes(10));
        createdAuditIds.add(id1);

        Long id2 = jdbcTemplate.queryForObject("""
                INSERT INTO audit_logs (actor_user_id, action, entity_type, entity_id, metadata, created_at)
                VALUES (?, 'TEST_ACTION_NEWER', 'test_entity', 102,
                        CAST('{"user_password": "superPassword123", "safeNote": "safe2", "email": "test.admin@dosth.com"}' AS jsonb), ?)
                RETURNING id
                """, Long.class, activeAdminId, now);
        createdAuditIds.add(id2);

        // Query with filters
        MvcResult result = mockMvc.perform(get("/api/v1/admin/audit-logs")
                        .param("actorUserId", activeAdminId.toString())
                        .param("entityType", "test_entity")
                        .param("action", "TEST_ACTION_NEWER", "TEST_ACTION_OLDER")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + activeAdminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content[0].id").value(id2)) // Newest first
                .andExpect(jsonPath("$.content[1].id").value(id1))
                .andExpect(jsonPath("$.content[0].actor.userId").value(activeAdminId))
                .andExpect(jsonPath("$.content[0].actor.username").value(activeAdminUsername))
                .andExpect(jsonPath("$.content[0].actor.role").value("ADMIN"))
                .andExpect(jsonPath("$.content[0].metadata.user_password").value("***"))
                .andExpect(jsonPath("$.content[0].metadata.safeNote").value("safe2"))
                .andExpect(jsonPath("$.content[0].metadata.email").value("te***in@dosth.com"))
                .andExpect(jsonPath("$.content[1].metadata.secretToken").value("***"))
                .andExpect(jsonPath("$.content[1].metadata.phone").value("+91******3210"))
                .andReturn();

        // Verification: raw secret strings NEVER appear anywhere in response body
        String body = result.getResponse().getContentAsString();
        assertThat(body).doesNotContain("superPassword123");
        assertThat(body).doesNotContain("raw_secret_xyz");
    }

    @Test
    @DisplayName("API093 - Read endpoint does NOT write to audit_logs (proven by unchanged row count)")
    void readingAuditLogsDoesNotWriteAuditRows() throws Exception {
        int countBefore = jdbcTemplate.queryForObject("SELECT count(*) FROM audit_logs", Integer.class);

        mockMvc.perform(get("/api/v1/admin/audit-logs")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + activeAdminToken))
                .andExpect(status().isOk());

        int countAfter = jdbcTemplate.queryForObject("SELECT count(*) FROM audit_logs", Integer.class);
        assertThat(countAfter).isEqualTo(countBefore);
    }
}
