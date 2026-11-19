package com.dosth.backend.admin;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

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
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.test.web.servlet.MockMvc;

@SpringBootTest
@AutoConfigureMockMvc
class AdminSecurityIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JwtEncoder jwtEncoder;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Value("${jwt.issuer:dosth-backend}")
    private String issuer;

    @Value("${jwt.audience:dosth-admin}")
    private String adminAudience;

    @Value("${jwt.app-audience:dosth-app}")
    private String appAudience;

    private final List<Long> createdUserIds = new ArrayList<>();

    private String adminToken;
    private String customerToken;
    private String helperToken;

    @BeforeEach
    void setUp() {
        long adminId = AdminTestSupport.createAdminUser(jdbcTemplate, AdminTestSupport.nextUsername(), "ACTIVE");
        long customerId = AdminTestSupport.createCustomerUser(jdbcTemplate, "ACTIVE");
        long helperId = AdminTestSupport.createHelperUser(jdbcTemplate, "APPROVED");

        createdUserIds.add(adminId);
        createdUserIds.add(customerId);
        createdUserIds.add(helperId);

        adminToken = AdminTestSupport.generateToken(jwtEncoder, issuer, adminAudience, adminId, "ADMIN");
        customerToken = AdminTestSupport.generateToken(jwtEncoder, issuer, appAudience, customerId, "CUSTOMER");
        helperToken = AdminTestSupport.generateToken(jwtEncoder, issuer, appAudience, helperId, "HELPER");
    }

    @AfterEach
    void tearDown() {
        for (Long uid : createdUserIds) {
            jdbcTemplate.update("DELETE FROM admin_credentials WHERE user_id = ?", uid);
            jdbcTemplate.update("DELETE FROM helper_profiles WHERE user_id = ?", uid);
            jdbcTemplate.update("DELETE FROM users WHERE id = ?", uid);
        }
        createdUserIds.clear();
    }

    @Test
    @DisplayName("Admin public auth login remains open without token, me requires token")
    void adminAuthEndpointsAccessibility() throws Exception {
        // Login endpoint is public: empty body produces 400 Bad Request, NOT 401 Unauthorized
        mockMvc.perform(post("/api/v1/admin/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isBadRequest());

        // /me endpoint requires authentication: no token produces 401 Unauthorized
        mockMvc.perform(get("/api/v1/admin/auth/me"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    @DisplayName("Customer and Helper tokens are rejected with 403 on all admin endpoints")
    void roleEnforcementOnAdminEndpoints() throws Exception {
        String[] endpoints = {
            "/api/v1/admin/auth/me",
            "/api/v1/admin/dashboard",
            "/api/v1/admin/categories"
        };

        for (String ep : endpoints) {
            // No token -> 401
            mockMvc.perform(get(ep))
                    .andExpect(status().isUnauthorized());

            // Customer token -> 403
            mockMvc.perform(get(ep).header("Authorization", "Bearer " + customerToken))
                    .andExpect(status().isForbidden());

            // Helper token -> 403
            mockMvc.perform(get(ep).header("Authorization", "Bearer " + helperToken))
                    .andExpect(status().isForbidden());

            // Admin token -> 200
            mockMvc.perform(get(ep).header("Authorization", "Bearer " + adminToken))
                    .andExpect(status().isOk());
        }
    }
}
