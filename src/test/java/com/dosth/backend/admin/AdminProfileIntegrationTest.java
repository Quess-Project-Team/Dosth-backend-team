package com.dosth.backend.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.nullValue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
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
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

@SpringBootTest
@AutoConfigureMockMvc
class AdminProfileIntegrationTest {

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
        for (Long uid : createdUserIds) {
            jdbcTemplate.update("DELETE FROM admin_credentials WHERE user_id = ?", uid);
            jdbcTemplate.update("DELETE FROM users WHERE id = ?", uid);
        }
        createdUserIds.clear();
    }

    @Test
    @DisplayName("P1 - Returns safe admin profile with zero secret leaks")
    void getAdminProfileSuccess() throws Exception {
        MvcResult result = mockMvc.perform(get("/api/v1/admin/auth/me")
                        .header("Authorization", "Bearer " + activeAdminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.userId").value(activeAdminId))
                .andExpect(jsonPath("$.username").value(activeAdminUsername))
                .andExpect(jsonPath("$.role").value("ADMIN"))
                .andExpect(jsonPath("$.accountStatus").value("ACTIVE"))
                .andExpect(jsonPath("$.totpEnabled").value(false))
                .andExpect(jsonPath("$.tokenExpiresAt").isNotEmpty())
                .andExpect(jsonPath("$.mustChangePassword").value(false))
                .andReturn();

        JsonNode root = objectMapper.readTree(result.getResponse().getContentAsString());
        assertThat(root.has("password")).isFalse();
        assertThat(root.has("passwordHash")).isFalse();
        assertThat(root.has("password_hash")).isFalse();
        assertThat(root.has("totpSecret")).isFalse();
        assertThat(root.has("totp_secret_encrypted")).isFalse();
        assertThat(root.has("recoveryCodes")).isFalse();
        assertThat(root.has("token")).isFalse();
    }

    @Test
    @DisplayName("P1 - Suspended admin account receives 401 ACCOUNT_INACTIVE")
    void suspendedAdminReceivesUnauthorized() throws Exception {
        String suspendedUsername = AdminTestSupport.nextUsername();
        long suspendedId = AdminTestSupport.createAdminUser(jdbcTemplate, suspendedUsername, "SUSPENDED");
        createdUserIds.add(suspendedId);

        String suspendedToken = AdminTestSupport.generateToken(jwtEncoder, issuer, adminAudience, suspendedId, "ADMIN");

        mockMvc.perform(get("/api/v1/admin/auth/me")
                        .header("Authorization", "Bearer " + suspendedToken))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("ACCOUNT_INACTIVE"));
    }

    @Test
    @DisplayName("P1 - Non-existent admin ID receives 404 Not Found")
    void nonExistentAdminReceivesNotFound() throws Exception {
        long nonExistentId = 99999999L;
        String ghostToken = AdminTestSupport.generateToken(jwtEncoder, issuer, adminAudience, nonExistentId, "ADMIN");

        mockMvc.perform(get("/api/v1/admin/auth/me")
                        .header("Authorization", "Bearer " + ghostToken))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("ADMIN_NOT_FOUND"));
    }
}
