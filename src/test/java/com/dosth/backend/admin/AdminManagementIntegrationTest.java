package com.dosth.backend.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.dosth.backend.common.exception.ApiException;
import com.dosth.backend.dto.AdminTokenResponse;
import com.dosth.backend.entity.User;
import com.dosth.backend.repository.UserRepository;
import com.dosth.backend.service.AdminManagementService;
import com.dosth.backend.service.AdminTokenService;
import com.dosth.backend.service.AuthInputNormalizer;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

@SpringBootTest
@AutoConfigureMockMvc
class AdminManagementIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private JwtEncoder jwtEncoder;

    @Autowired
    private AdminTokenService adminTokenService;

    @Autowired
    private AdminManagementService adminManagementService;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private PasswordEncoder passwordEncoder;

    @Autowired
    private ObjectMapper objectMapper;

    @Value("${jwt.issuer:dosth-backend}")
    private String issuer;

    @Value("${jwt.audience:dosth-admin}")
    private String adminAudience;

    private final List<Long> createdUserIds = new ArrayList<>();

    @AfterEach
    void tearDown() {
        for (Long uid : createdUserIds) {
            jdbcTemplate.update("DELETE FROM audit_logs WHERE actor_user_id = ?", uid);
            jdbcTemplate.update(
                    "DELETE FROM admin_mfa_challenges WHERE admin_credential_id IN (SELECT id FROM admin_credentials WHERE user_id = ?)",
                    uid
            );
            jdbcTemplate.update(
                    "DELETE FROM admin_recovery_codes WHERE admin_credential_id IN (SELECT id FROM admin_credentials WHERE user_id = ?)",
                    uid
            );
            jdbcTemplate.update("DELETE FROM refresh_tokens WHERE user_id = ?", uid);
            jdbcTemplate.update("DELETE FROM helper_profiles WHERE user_id = ?", uid);
            jdbcTemplate.update("DELETE FROM admin_credentials WHERE user_id = ?", uid);
        }
        for (Long uid : createdUserIds) {
            jdbcTemplate.update("DELETE FROM users WHERE id = ?", uid);
        }
        createdUserIds.clear();
    }

    @Test
    @DisplayName("Security: unauthenticated receives 401 and customer/helper tokens receive 403 on all /api/v1/admin/admins routes")
    void enforcesAdminAuthenticationAndAuthorization() throws Exception {
        mockMvc.perform(get("/api/v1/admin/admins")).andExpect(status().isUnauthorized());
        mockMvc.perform(post("/api/v1/admin/admins")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"xadmin\"}"))
                .andExpect(status().isUnauthorized());

        long customerId = AdminTestSupport.createCustomerUser(jdbcTemplate, "ACTIVE");
        createdUserIds.add(customerId);
        String customerToken = AdminTestSupport.generateToken(jwtEncoder, issuer, adminAudience, customerId, "CUSTOMER");

        long helperId = AdminTestSupport.createHelperUser(jdbcTemplate, "APPROVED");
        createdUserIds.add(helperId);
        String helperToken = AdminTestSupport.generateToken(jwtEncoder, issuer, adminAudience, helperId, "HELPER");

        for (String token : List.of(customerToken, helperToken)) {
            mockMvc.perform(get("/api/v1/admin/admins").header("Authorization", "Bearer " + token))
                    .andExpect(status().isForbidden());
            mockMvc.perform(post("/api/v1/admin/admins").header("Authorization", "Bearer " + token)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"username\":\"xadmin\"}"))
                    .andExpect(status().isForbidden());
            mockMvc.perform(patch("/api/v1/admin/admins/1/deactivate").header("Authorization", "Bearer " + token))
                    .andExpect(status().isForbidden());
            mockMvc.perform(delete("/api/v1/admin/admins/1").header("Authorization", "Bearer " + token))
                    .andExpect(status().isForbidden());
            mockMvc.perform(post("/api/v1/admin/admins/1/reset-password").header("Authorization", "Bearer " + token))
                    .andExpect(status().isForbidden());
        }
    }

    @Test
    @DisplayName("Create admin generates +0 placeholder phone, 16-char unambiguous password, Cache-Control: no-store, audit without secrets, and supports username reuse after soft delete")
    void createListDuplicateAndSoftDeleteUsernameReuse() throws Exception {
        String actorUsername = AdminTestSupport.nextUsername();
        long actorId = AdminTestSupport.createAdminUser(jdbcTemplate, actorUsername, "ACTIVE", false);
        createdUserIds.add(actorId);
        String actorToken = AdminTestSupport.generateAdminToken(jwtEncoder, issuer, adminAudience, actorId, 0L);

        String targetUsername = AdminTestSupport.nextUsername();

        // 1. Create
        MvcResult createResult = mockMvc.perform(post("/api/v1/admin/admins")
                        .header("Authorization", "Bearer " + actorToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("username", "  " + targetUsername.toUpperCase(Locale.ROOT) + " "))))
                .andExpect(status().isCreated())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.username").value(targetUsername))
                .andExpect(jsonPath("$.status").value("ACTIVE"))
                .andExpect(jsonPath("$.mustChangePassword").value(true))
                .andExpect(jsonPath("$.temporaryPassword").isNotEmpty())
                .andReturn();

        JsonNode createdJson = objectMapper.readTree(createResult.getResponse().getContentAsString());
        long targetId = createdJson.path("userId").asLong();
        createdUserIds.add(targetId);
        String tempPw = createdJson.path("temporaryPassword").asText();
        assertThat(tempPw).hasSize(16);
        assertThat(tempPw).doesNotContain("0", "O", "o", "1", "l", "I");
        AuthInputNormalizer.validatePassword(tempPw, targetUsername);

        String phone = jdbcTemplate.queryForObject("SELECT phone FROM users WHERE id = ?", String.class, targetId);
        assertThat(phone).startsWith("+0").hasSizeLessThanOrEqualTo(20);

        String hash = jdbcTemplate.queryForObject("SELECT password_hash FROM admin_credentials WHERE user_id = ?", String.class, targetId);
        assertThat(passwordEncoder.matches(tempPw, hash)).isTrue();

        // 2. Duplicate username -> 409 USERNAME_TAKEN
        mockMvc.perform(post("/api/v1/admin/admins")
                        .header("Authorization", "Bearer " + actorToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("username", targetUsername))))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("USERNAME_TAKEN"));

        // 3. List filters & shape (createdBy, isCurrent, no secret fields, excludes deleted by default)
        MvcResult listRes = mockMvc.perform(get("/api/v1/admin/admins")
                        .header("Authorization", "Bearer " + actorToken)
                        .param("q", targetUsername)
                        .param("status", "ACTIVE"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content.length()").value(1))
                .andExpect(jsonPath("$.content[0].userId").value(targetId))
                .andExpect(jsonPath("$.content[0].username").value(targetUsername))
                .andExpect(jsonPath("$.content[0].createdBy.userId").value(actorId))
                .andExpect(jsonPath("$.content[0].createdBy.username").value(actorUsername))
                .andExpect(jsonPath("$.content[0].isCurrent").value(false))
                .andExpect(jsonPath("$.content[0].passwordHash").doesNotExist())
                .andExpect(jsonPath("$.content[0].password_hash").doesNotExist())
                .andExpect(jsonPath("$.content[0].totpSecret").doesNotExist())
                .andExpect(jsonPath("$.content[0].tokenVersion").doesNotExist())
                .andExpect(jsonPath("$.content[0].lastLoginAt").doesNotExist())
                .andReturn();
        assertThat(listRes.getResponse().getContentAsString()).doesNotContain(tempPw);

        // isCurrent=true for caller
        mockMvc.perform(get("/api/v1/admin/admins")
                        .header("Authorization", "Bearer " + actorToken)
                        .param("q", actorUsername))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content[0].userId").value(actorId))
                .andExpect(jsonPath("$.content[0].isCurrent").value(true));

        // 4. Soft-delete -> 204, excluded by default, included when includeDeleted=true, username reusable
        mockMvc.perform(delete("/api/v1/admin/admins/" + targetId)
                        .header("Authorization", "Bearer " + actorToken))
                .andExpect(status().isNoContent());

        mockMvc.perform(get("/api/v1/admin/admins")
                        .header("Authorization", "Bearer " + actorToken)
                        .param("q", targetUsername))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content.length()").value(0));

        mockMvc.perform(get("/api/v1/admin/admins")
                        .header("Authorization", "Bearer " + actorToken)
                        .param("q", targetUsername)
                        .param("includeDeleted", "true"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content.length()").value(1))
                .andExpect(jsonPath("$.content[0].deletedAt").isNotEmpty());

        // Double delete -> 409 ADMIN_ALREADY_DELETED
        mockMvc.perform(delete("/api/v1/admin/admins/" + targetId)
                        .header("Authorization", "Bearer " + actorToken))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("ADMIN_ALREADY_DELETED"));

        // Reuse soft-deleted username -> 201 Created
        MvcResult reuseRes = mockMvc.perform(post("/api/v1/admin/admins")
                        .header("Authorization", "Bearer " + actorToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("username", targetUsername))))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.username").value(targetUsername))
                .andReturn();
        createdUserIds.add(objectMapper.readTree(reuseRes.getResponse().getContentAsString()).path("userId").asLong());

        // Audit rows verified without secrets
        List<Map<String, Object>> audits = jdbcTemplate.queryForList(
                "SELECT action, metadata::text AS meta FROM audit_logs WHERE actor_user_id = ? AND action IN ('ADMIN_CREATED', 'ADMIN_DELETED')",
                actorId
        );
        assertThat(audits).extracting(r -> String.valueOf(r.get("action"))).contains("ADMIN_CREATED", "ADMIN_DELETED");
        for (Map<String, Object> row : audits) {
            assertThat(String.valueOf(row.get("meta"))).doesNotContain(tempPw).doesNotContain(hash);
        }
    }

    @Test
    @DisplayName("Deactivate, reactivate, reset-password, self-action, and non-admin 404 guards")
    void lifecycleTransitionsAndSafetyGuards() throws Exception {
        String actorUsername = AdminTestSupport.nextUsername();
        long actorId = AdminTestSupport.createAdminUser(jdbcTemplate, actorUsername, "ACTIVE", false);
        createdUserIds.add(actorId);
        String actorToken = AdminTestSupport.generateAdminToken(jwtEncoder, issuer, adminAudience, actorId, 0L);

        // Create target admin
        String targetUsername = AdminTestSupport.nextUsername();
        MvcResult created = mockMvc.perform(post("/api/v1/admin/admins")
                        .header("Authorization", "Bearer " + actorToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("username", targetUsername))))
                .andExpect(status().isCreated())
                .andReturn();
        JsonNode createdNode = objectMapper.readTree(created.getResponse().getContentAsString());
        long targetId = createdNode.path("userId").asLong();
        createdUserIds.add(targetId);
        String tempPw1 = createdNode.path("temporaryPassword").asText();

        // Issue session tokens for target admin
        User targetUser = userRepository.findById(targetId).orElseThrow();
        AdminTokenResponse targetTokens = adminTokenService.issueTokens(targetUser);

        // Deactivate -> immediate 401 ACCOUNT_INACTIVE & refresh fails & login fails
        mockMvc.perform(patch("/api/v1/admin/admins/" + targetId + "/deactivate")
                        .header("Authorization", "Bearer " + actorToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("DEACTIVATED"));

        mockMvc.perform(get("/api/v1/admin/auth/me").header("Authorization", "Bearer " + targetTokens.accessToken()))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("ACCOUNT_INACTIVE"));

        mockMvc.perform(post("/api/v1/admin/auth/refresh")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("refreshToken", targetTokens.refreshToken()))))
                .andExpect(status().isUnauthorized());

        mockMvc.perform(post("/api/v1/admin/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("username", targetUsername, "password", tempPw1))))
                .andExpect(status().isUnauthorized());

        // Reactivate -> login works again
        mockMvc.perform(patch("/api/v1/admin/admins/" + targetId + "/reactivate")
                        .header("Authorization", "Bearer " + actorToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("ACTIVE"));

        mockMvc.perform(post("/api/v1/admin/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("username", targetUsername, "password", tempPw1))))
                .andExpect(status().isOk());

        // Issue fresh session tokens before password reset
        targetUser = userRepository.findById(targetId).orElseThrow();
        AdminTokenResponse activeTargetTokens = adminTokenService.issueTokens(targetUser);

        // Reset temporary password -> old token 401 TOKEN_REVOKED, old password fails login, new temp password works
        MvcResult resetRes = mockMvc.perform(post("/api/v1/admin/admins/" + targetId + "/reset-password")
                        .header("Authorization", "Bearer " + actorToken))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.userId").value(targetId))
                .andExpect(jsonPath("$.username").value(targetUsername))
                .andExpect(jsonPath("$.mustChangePassword").value(true))
                .andExpect(jsonPath("$.temporaryPassword").isNotEmpty())
                .andReturn();
        String tempPw2 = objectMapper.readTree(resetRes.getResponse().getContentAsString()).path("temporaryPassword").asText();
        assertThat(tempPw2).isNotEqualTo(tempPw1);

        mockMvc.perform(get("/api/v1/admin/auth/me").header("Authorization", "Bearer " + activeTargetTokens.accessToken()))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("TOKEN_REVOKED"));

        mockMvc.perform(post("/api/v1/admin/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("username", targetUsername, "password", tempPw1))))
                .andExpect(status().isUnauthorized());

        mockMvc.perform(post("/api/v1/admin/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("username", targetUsername, "password", tempPw2))))
                .andExpect(status().isOk());

        // Self-actions -> 409 ADMIN_SELF_ACTION_FORBIDDEN
        mockMvc.perform(patch("/api/v1/admin/admins/" + actorId + "/deactivate").header("Authorization", "Bearer " + actorToken))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("ADMIN_SELF_ACTION_FORBIDDEN"));
        mockMvc.perform(patch("/api/v1/admin/admins/" + actorId + "/reactivate").header("Authorization", "Bearer " + actorToken))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("ADMIN_SELF_ACTION_FORBIDDEN"));
        mockMvc.perform(delete("/api/v1/admin/admins/" + actorId).header("Authorization", "Bearer " + actorToken))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("ADMIN_SELF_ACTION_FORBIDDEN"));
        mockMvc.perform(post("/api/v1/admin/admins/" + actorId + "/reset-password").header("Authorization", "Bearer " + actorToken))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("ADMIN_SELF_ACTION_FORBIDDEN"));

        // Customer / Helper / unknown IDs -> 404 ADMIN_NOT_FOUND
        long customerId = AdminTestSupport.createCustomerUser(jdbcTemplate, "ACTIVE");
        createdUserIds.add(customerId);
        for (long nonAdminId : List.of(customerId, 99999999L)) {
            mockMvc.perform(patch("/api/v1/admin/admins/" + nonAdminId + "/deactivate").header("Authorization", "Bearer " + actorToken))
                    .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("ADMIN_NOT_FOUND"));
            mockMvc.perform(delete("/api/v1/admin/admins/" + nonAdminId).header("Authorization", "Bearer " + actorToken))
                    .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("ADMIN_NOT_FOUND"));
            mockMvc.perform(post("/api/v1/admin/admins/" + nonAdminId + "/reset-password").header("Authorization", "Bearer " + actorToken))
                    .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("ADMIN_NOT_FOUND"));
        }
    }

    @Test
    @DisplayName("Concurrent two-admins-deactivate-each-other leaves exactly 1 active admin via ordered FOR UPDATE locking")
    void concurrentMutualDeactivationProtectsLastActiveAdmin() throws Exception {
        long adminA = AdminTestSupport.createAdminUser(jdbcTemplate, AdminTestSupport.nextUsername(), "ACTIVE", false);
        long adminB = AdminTestSupport.createAdminUser(jdbcTemplate, AdminTestSupport.nextUsername(), "ACTIVE", false);
        createdUserIds.add(adminA);
        createdUserIds.add(adminB);

        // Temporarily snapshot and deactivate any pre-existing active non-deleted admins so only adminA & adminB are active
        List<Long> otherActiveAdmins = jdbcTemplate.queryForList(
                """
                SELECT u.id FROM users u
                JOIN admin_credentials ac ON ac.user_id = u.id
                WHERE u.role = 'ADMIN'::user_role
                  AND u.status = 'ACTIVE'::user_status
                  AND ac.deleted_at IS NULL
                  AND u.id NOT IN (?, ?)
                """,
                Long.class,
                adminA,
                adminB
        );
        if (!otherActiveAdmins.isEmpty()) {
            for (Long otherId : otherActiveAdmins) {
                jdbcTemplate.update("UPDATE users SET status = CAST('DEACTIVATED' AS user_status) WHERE id = ?", otherId);
            }
        }

        try (var pool = Executors.newFixedThreadPool(2)) {
            CountDownLatch ready = new CountDownLatch(2);
            CountDownLatch go = new CountDownLatch(1);

            Callable<String> taskA = () -> {
                ready.countDown();
                go.await();
                try {
                    adminManagementService.deactivateAdmin(adminA, adminB);
                    return "OK";
                } catch (ApiException ex) {
                    return ex.getCode();
                }
            };

            Callable<String> taskB = () -> {
                ready.countDown();
                go.await();
                try {
                    adminManagementService.deactivateAdmin(adminB, adminA);
                    return "OK";
                } catch (ApiException ex) {
                    return ex.getCode();
                }
            };

            Future<String> fA = pool.submit(taskA);
            Future<String> fB = pool.submit(taskB);
            ready.await();
            go.countDown();

            List<String> outcomes = List.of(fA.get(), fB.get());
            assertThat(outcomes).containsExactlyInAnyOrder("OK", "LAST_ACTIVE_ADMIN_PROTECTED");

            Integer activeRemaining = jdbcTemplate.queryForObject(
                    """
                    SELECT COUNT(*) FROM users u
                    JOIN admin_credentials ac ON ac.user_id = u.id
                    WHERE u.role = 'ADMIN'::user_role
                      AND u.status = 'ACTIVE'::user_status
                      AND ac.deleted_at IS NULL
                      AND u.id IN (?, ?)
                    """,
                    Integer.class,
                    adminA,
                    adminB
            );
            assertThat(activeRemaining).isEqualTo(1);
        } finally {
            for (Long otherId : otherActiveAdmins) {
                jdbcTemplate.update("UPDATE users SET status = CAST('ACTIVE' AS user_status) WHERE id = ?", otherId);
            }
        }
    }

    @Test
    @DisplayName("End-to-end onboarding: admin A creates admin B -> B enrolls TOTP -> logs in (mustChangePassword=true) -> blocked by 403 -> changes password -> accesses dashboard")
    void endToEndPanelCreatedAdminFirstLoginFlow() throws Exception {
        String adminAUsername = AdminTestSupport.nextUsername();
        long adminAId = AdminTestSupport.createAdminUser(jdbcTemplate, adminAUsername, "ACTIVE", false);
        createdUserIds.add(adminAId);
        String adminAToken = AdminTestSupport.generateAdminToken(jwtEncoder, issuer, adminAudience, adminAId, 0L);

        // 1. Admin A creates Admin B
        String adminBUsername = AdminTestSupport.nextUsername();
        MvcResult createRes = mockMvc.perform(post("/api/v1/admin/admins")
                        .header("Authorization", "Bearer " + adminAToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("username", adminBUsername))))
                .andExpect(status().isCreated())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.mustChangePassword").value(true))
                .andReturn();
        JsonNode createdB = objectMapper.readTree(createRes.getResponse().getContentAsString());
        long adminBId = createdB.path("userId").asLong();
        createdUserIds.add(adminBId);
        String tempPassword = createdB.path("temporaryPassword").asText();

        // 2. Admin B logs in with temporary password -> TOTP_ENROLLMENT
        MvcResult enrollLoginRes = mockMvc.perform(post("/api/v1/admin/auth/login")
                        .with(req -> {
                            req.setRemoteAddr("10.0.1.50");
                            return req;
                        })
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "username", adminBUsername,
                                "password", tempPassword
                        ))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.nextStep").value("TOTP_ENROLLMENT"))
                .andReturn();
        String enrollChallenge = objectMapper.readTree(enrollLoginRes.getResponse().getContentAsString()).path("challenge").asText();

        // 3. Admin B starts TOTP enrollment
        MvcResult enrollStartRes = mockMvc.perform(post("/api/v1/admin/auth/totp/enroll")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("challenge", enrollChallenge))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.secret").isNotEmpty())
                .andReturn();
        String totpSecret = objectMapper.readTree(enrollStartRes.getResponse().getContentAsString()).path("secret").asText();

        // Use steps T-1, T, T+1 (all within TotpService's +/-1 step window) so enroll, login verify, and password change run cleanly
        long baseStep = System.currentTimeMillis() / 1000L / 30L;
        String enrollCode = generateTotpAtStep(totpSecret, baseStep - 1);
        String verifyCode = generateTotpAtStep(totpSecret, baseStep);
        String changeCode = generateTotpAtStep(totpSecret, baseStep + 1);

        // 4. Verify TOTP enrollment
        mockMvc.perform(post("/api/v1/admin/auth/totp/enroll/verify")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("challenge", enrollChallenge, "code", enrollCode))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.recoveryCodes").isArray());

        // 5. Normal login -> TOTP_VERIFICATION
        MvcResult secondLoginRes = mockMvc.perform(post("/api/v1/admin/auth/login")
                        .with(req -> {
                            req.setRemoteAddr("10.0.1.50");
                            return req;
                        })
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("username", adminBUsername, "password", tempPassword))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.nextStep").value("TOTP_VERIFICATION"))
                .andReturn();
        String loginChallenge = objectMapper.readTree(secondLoginRes.getResponse().getContentAsString()).path("challenge").asText();

        // 6. Verify TOTP -> receives initial tokens with mustChangePassword=true
        MvcResult tokRes = mockMvc.perform(post("/api/v1/admin/auth/totp/verify")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("challenge", loginChallenge, "code", verifyCode))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.mustChangePassword").value(true))
                .andExpect(jsonPath("$.accessToken").isNotEmpty())
                .andReturn();
        String restrictedToken = objectMapper.readTree(tokRes.getResponse().getContentAsString()).path("accessToken").asText();

        // 7. Blocked from dashboard & admin directory (403 PASSWORD_CHANGE_REQUIRED), allowed on /me
        mockMvc.perform(get("/api/v1/admin/dashboard").header("Authorization", "Bearer " + restrictedToken))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("PASSWORD_CHANGE_REQUIRED"));

        mockMvc.perform(get("/api/v1/admin/admins").header("Authorization", "Bearer " + restrictedToken))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("PASSWORD_CHANGE_REQUIRED"));

        mockMvc.perform(get("/api/v1/admin/auth/me").header("Authorization", "Bearer " + restrictedToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.mustChangePassword").value(true));

        // 8. Change password with username + temp password + TOTP + strong new password -> fresh tokens, mustChangePassword=false
        String permanentPassword = "PermanentStrong@789!";
        MvcResult changedRes = mockMvc.perform(post("/api/v1/admin/auth/change-password")
                        .with(req -> {
                            req.setRemoteAddr("10.0.1.50");
                            return req;
                        })
                        .header("Authorization", "Bearer " + restrictedToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "username", adminBUsername,
                                "currentPassword", tempPassword,
                                "newPassword", permanentPassword,
                                "totpCode", changeCode
                        ))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.mustChangePassword").value(false))
                .andExpect(jsonPath("$.accessToken").isNotEmpty())
                .andReturn();
        String fullAccessToken = objectMapper.readTree(changedRes.getResponse().getContentAsString()).path("accessToken").asText();

        // 9. Admin B can now access dashboard & manage directory; old restrictedToken is revoked (401 TOKEN_REVOKED)
        mockMvc.perform(get("/api/v1/admin/dashboard").header("Authorization", "Bearer " + fullAccessToken))
                .andExpect(status().isOk());
        mockMvc.perform(get("/api/v1/admin/admins").header("Authorization", "Bearer " + fullAccessToken))
                .andExpect(status().isOk());
        mockMvc.perform(get("/api/v1/admin/dashboard").header("Authorization", "Bearer " + restrictedToken))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("TOKEN_REVOKED"));
    }

    private String generateTotpAtStep(String base32Secret, long timeStep) throws Exception {
        byte[] key = decodeBase32(base32Secret);
        byte[] counter = ByteBuffer.allocate(Long.BYTES).putLong(timeStep).array();
        Mac mac = Mac.getInstance("HmacSHA1");
        mac.init(new SecretKeySpec(key, "HmacSHA1"));
        byte[] hash = mac.doFinal(counter);
        int offset = hash[hash.length - 1] & 0x0F;
        int binary = ((hash[offset] & 0x7F) << 24)
                | ((hash[offset + 1] & 0xFF) << 16)
                | ((hash[offset + 2] & 0xFF) << 8)
                | (hash[offset + 3] & 0xFF);
        return String.format(Locale.ROOT, "%06d", binary % 1_000_000);
    }

    private byte[] decodeBase32(String input) {
        String alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567";
        String normalized = input.trim().replace("=", "").toUpperCase(Locale.ROOT);
        byte[] out = new byte[(normalized.length() * 5) / 8];
        int buffer = 0;
        int bitsLeft = 0;
        int idx = 0;
        for (int i = 0; i < normalized.length(); i++) {
            int val = alphabet.indexOf(normalized.charAt(i));
            buffer = (buffer << 5) | val;
            bitsLeft += 5;
            if (bitsLeft >= 8) {
                out[idx++] = (byte) ((buffer >> (bitsLeft - 8)) & 0xFF);
                bitsLeft -= 8;
            }
        }
        return out;
    }
}
