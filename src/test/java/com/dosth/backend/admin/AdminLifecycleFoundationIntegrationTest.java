package com.dosth.backend.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.dosth.backend.dto.AdminTokenResponse;
import com.dosth.backend.entity.User;
import com.dosth.backend.repository.UserRepository;
import com.dosth.backend.service.AdminTokenService;
import com.dosth.backend.service.TotpSecretEncryptionService;
import com.dosth.backend.service.TotpService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.ByteBuffer;
import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

@SpringBootTest
@AutoConfigureMockMvc
class AdminLifecycleFoundationIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private JwtEncoder jwtEncoder;

    @Autowired
    private JwtDecoder jwtDecoder;

    @Autowired
    private AdminTokenService adminTokenService;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private PasswordEncoder passwordEncoder;

    @Autowired
    private TotpService totpService;

    @Autowired
    private TotpSecretEncryptionService totpEncryptionService;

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
            jdbcTemplate.update("DELETE FROM admin_credentials WHERE user_id = ?", uid);
            jdbcTemplate.update("DELETE FROM users WHERE id = ?", uid);
        }
        createdUserIds.clear();
    }

    @Test
    @DisplayName("V16 schema preserves defaults and allows username reuse after soft delete")
    void v16ConstraintsAllowUsernameReuseAfterSoftDelete() {
        String sharedUsername = AdminTestSupport.nextUsername();
        long firstAdminId = AdminTestSupport.createAdminUser(jdbcTemplate, sharedUsername, "ACTIVE", false);
        createdUserIds.add(firstAdminId);

        Map<String, Object> defaults = jdbcTemplate.queryForMap(
                "SELECT must_change_password, token_version FROM admin_credentials WHERE user_id = ?",
                firstAdminId
        );
        assertThat(defaults.get("must_change_password")).isEqualTo(false);
        assertThat(((Number) defaults.get("token_version")).longValue()).isZero();

        long secondAdminId = createAdminUserRowOnly("ACTIVE");
        createdUserIds.add(secondAdminId);

        assertThatThrownBy(() -> jdbcTemplate.update(
                "INSERT INTO admin_credentials (user_id, username, password_hash, totp_enabled, created_at, updated_at) VALUES (?, ?, 'dummy', false, NOW(), NOW())",
                secondAdminId, sharedUsername
        )).isInstanceOf(DataIntegrityViolationException.class);

        jdbcTemplate.update(
                "UPDATE admin_credentials SET deleted_at = NOW(), deleted_by = ? WHERE user_id = ?",
                firstAdminId, firstAdminId
        );
        jdbcTemplate.update(
                "INSERT INTO admin_credentials (user_id, username, password_hash, totp_enabled, created_at, updated_at) VALUES (?, ?, 'dummy', false, NOW(), NOW())",
                secondAdminId, sharedUsername
        );
    }

    @Test
    @DisplayName("Per-request session filter enforces ACCOUNT_INACTIVE, TOKEN_REVOKED, legacy tv=0 compatibility, and PASSWORD_CHANGE_REQUIRED")
    void sessionFilterEnforcesLifecycleAndPasswordChangeRules() throws Exception {
        String username = AdminTestSupport.nextUsername();
        long adminId = AdminTestSupport.createAdminUser(jdbcTemplate, username, "ACTIVE", false);
        createdUserIds.add(adminId);

        String legacyTokenWithoutTv = AdminTestSupport.generateToken(jwtEncoder, issuer, adminAudience, adminId, "ADMIN");
        mockMvc.perform(get("/api/v1/admin/dashboard")
                        .header("Authorization", "Bearer " + legacyTokenWithoutTv))
                .andExpect(status().isOk());

        jdbcTemplate.update("UPDATE admin_credentials SET token_version = 1 WHERE user_id = ?", adminId);
        mockMvc.perform(get("/api/v1/admin/dashboard")
                        .header("Authorization", "Bearer " + legacyTokenWithoutTv))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("TOKEN_REVOKED"));

        mockMvc.perform(get("/api/v1/bookings/999999/bill")
                        .header("Authorization", "Bearer " + legacyTokenWithoutTv))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("TOKEN_REVOKED"));

        String tv1Token = AdminTestSupport.generateAdminToken(jwtEncoder, issuer, adminAudience, adminId, 1L);
        mockMvc.perform(get("/api/v1/admin/dashboard")
                        .header("Authorization", "Bearer " + tv1Token))
                .andExpect(status().isOk());

        jdbcTemplate.update("UPDATE admin_credentials SET must_change_password = TRUE WHERE user_id = ?", adminId);
        mockMvc.perform(get("/api/v1/admin/auth/me")
                        .header("Authorization", "Bearer " + tv1Token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.mustChangePassword").value(true))
                .andExpect(jsonPath("$.role").value("ADMIN"));

        mockMvc.perform(get("/api/v1/admin/dashboard")
                        .header("Authorization", "Bearer " + tv1Token))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("PASSWORD_CHANGE_REQUIRED"));

        mockMvc.perform(get("/api/v1/bookings/999999/bill")
                        .header("Authorization", "Bearer " + tv1Token))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("PASSWORD_CHANGE_REQUIRED"));

        jdbcTemplate.update("UPDATE admin_credentials SET deleted_at = NOW() WHERE user_id = ?", adminId);
        mockMvc.perform(get("/api/v1/admin/auth/me")
                        .header("Authorization", "Bearer " + tv1Token))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("ACCOUNT_INACTIVE"));
    }

    @Test
    @DisplayName("Admin /me and JWT carry ADMIN role, tv, and mustChangePassword")
    void adminProfileAndJwtAuthorities() throws Exception {
        String username = AdminTestSupport.nextUsername();
        long adminId = AdminTestSupport.createAdminUser(jdbcTemplate, username, "ACTIVE", false);
        createdUserIds.add(adminId);

        User adminUser = userRepository.findById(adminId).orElseThrow();
        AdminTokenResponse issued = adminTokenService.issueTokens(adminUser);
        Jwt decoded = jwtDecoder.decode(issued.accessToken());

        assertThat(decoded.getClaimAsStringList("roles")).containsExactly("ADMIN");
        assertThat((Long) decoded.getClaim("tv")).isEqualTo(0L);
        assertThat(issued.mustChangePassword()).isFalse();

        mockMvc.perform(get("/api/v1/admin/auth/me")
                        .header("Authorization", "Bearer " + issued.accessToken()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.role").value("ADMIN"))
                .andExpect(jsonPath("$.mustChangePassword").value(false));
    }

    @Test
    @DisplayName("Soft-deleted admin cannot log in even with valid password")
    void softDeletedAdminCannotLogin() throws Exception {
        String deletedUsername = AdminTestSupport.nextUsername();
        long deletedId = AdminTestSupport.createAdminUser(jdbcTemplate, deletedUsername, "ACTIVE", false);
        createdUserIds.add(deletedId);

        String hash = passwordEncoder.encode("SecretPass@123");
        jdbcTemplate.update(
                "UPDATE admin_credentials SET password_hash = ?, deleted_at = NOW() WHERE user_id = ?",
                hash, deletedId
        );

        mockMvc.perform(post("/api/v1/admin/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "username", deletedUsername,
                                "password", "SecretPass@123"
                        ))))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.message").value("Invalid username or password"));
    }

    @Test
    @DisplayName("POST /api/v1/admin/auth/change-password requires unauthenticated 401, uniform 400 INVALID_CREDENTIALS, replay protection, and rotates tokens")
    void changePasswordRequiresTotpReauthRotatesTokensAndBlocksReplay() throws Exception {
        String username = AdminTestSupport.nextUsername();
        long adminId = AdminTestSupport.createAdminUser(jdbcTemplate, username, "ACTIVE", true);
        createdUserIds.add(adminId);

        String initialPassword = "TempPassword@123";
        String newPassword = "UpdatedStrong@456";
        String initialHash = passwordEncoder.encode(initialPassword);
        String totpSecret = totpService.generateSecret();
        jdbcTemplate.update(
                "UPDATE admin_credentials SET password_hash = ?, totp_enabled = TRUE, totp_secret_encrypted = ? WHERE user_id = ?",
                initialHash, totpEncryptionService.encrypt(totpSecret), adminId
        );

        User adminUser = userRepository.findById(adminId).orElseThrow();
        AdminTokenResponse initialTokens = adminTokenService.issueTokens(adminUser);
        assertThat(initialTokens.mustChangePassword()).isTrue();

        String validCode = generateCurrentTotp(totpSecret);
        String wrongCode = validCode.equals("000000") ? "000001" : "000000";

        // Unauthenticated call -> 401
        mockMvc.perform(post("/api/v1/admin/auth/change-password")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "username", username,
                                "currentPassword", initialPassword,
                                "newPassword", newPassword,
                                "totpCode", validCode
                        ))))
                .andExpect(status().isUnauthorized());

        // Use isolated remoteAddr so repeated failure checks do not eat 127.0.0.1 IP quota
        // Wrong username -> 400 INVALID_CREDENTIALS
        mockMvc.perform(post("/api/v1/admin/auth/change-password")
                        .with(req -> {
                            req.setRemoteAddr("10.0.0.11");
                            return req;
                        })
                        .header("Authorization", "Bearer " + initialTokens.accessToken())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "username", "wrong_user",
                                "currentPassword", initialPassword,
                                "newPassword", newPassword,
                                "totpCode", validCode
                        ))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_CREDENTIALS"))
                .andExpect(jsonPath("$.message").value("Invalid username, password or authentication code"));

        // Wrong current password -> identical 400 INVALID_CREDENTIALS, and TOTP step NOT consumed
        mockMvc.perform(post("/api/v1/admin/auth/change-password")
                        .with(req -> {
                            req.setRemoteAddr("10.0.0.11");
                            return req;
                        })
                        .header("Authorization", "Bearer " + initialTokens.accessToken())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "username", username,
                                "currentPassword", "WrongPassword@123",
                                "newPassword", newPassword,
                                "totpCode", validCode
                        ))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_CREDENTIALS"))
                .andExpect(jsonPath("$.message").value("Invalid username, password or authentication code"));

        // Wrong TOTP code -> identical 400 INVALID_CREDENTIALS
        mockMvc.perform(post("/api/v1/admin/auth/change-password")
                        .with(req -> {
                            req.setRemoteAddr("10.0.0.11");
                            return req;
                        })
                        .header("Authorization", "Bearer " + initialTokens.accessToken())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "username", username,
                                "currentPassword", initialPassword,
                                "newPassword", newPassword,
                                "totpCode", wrongCode
                        ))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_CREDENTIALS"))
                .andExpect(jsonPath("$.message").value("Invalid username, password or authentication code"));

        // Weak newPassword after valid credentials -> 400 VALIDATION_ERROR (tx rolls back so validCode remains usable)
        mockMvc.perform(post("/api/v1/admin/auth/change-password")
                        .with(req -> {
                            req.setRemoteAddr("10.0.0.11");
                            return req;
                        })
                        .header("Authorization", "Bearer " + initialTokens.accessToken())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "username", username,
                                "currentPassword", initialPassword,
                                "newPassword", "weak",
                                "totpCode", validCode
                        ))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"))
                .andExpect(jsonPath("$.fieldErrors[0].field").value("newPassword"));

        // Failed attempts did NOT change password hash or bump token_version
        Map<String, Object> untouched = jdbcTemplate.queryForMap(
                "SELECT token_version, password_hash, last_totp_step FROM admin_credentials WHERE user_id = ?",
                adminId
        );
        assertThat(((Number) untouched.get("token_version")).longValue()).isZero();
        assertThat(untouched.get("password_hash")).isEqualTo(initialHash);
        assertThat(untouched.get("last_totp_step")).isNull();

        // Successful change-password while must_change_password = true
        MvcResult result = mockMvc.perform(post("/api/v1/admin/auth/change-password")
                        .with(req -> {
                            req.setRemoteAddr("10.0.0.12");
                            return req;
                        })
                        .header("Authorization", "Bearer " + initialTokens.accessToken())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "username", "  " + username.toUpperCase(Locale.ROOT) + "  ",
                                "currentPassword", initialPassword,
                                "newPassword", newPassword,
                                "totpCode", validCode
                        ))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.tokenType").value("Bearer"))
                .andExpect(jsonPath("$.mustChangePassword").value(false))
                .andReturn();

        JsonNode body = objectMapper.readTree(result.getResponse().getContentAsString());
        String freshAccess = body.path("accessToken").asText();
        Jwt freshDecoded = jwtDecoder.decode(freshAccess);
        assertThat((Long) freshDecoded.getClaim("tv")).isEqualTo(1L);

        // DB state updated cleanly including last_totp_step replay watermark
        Map<String, Object> credRow = jdbcTemplate.queryForMap(
                "SELECT must_change_password, password_changed_at, token_version, password_hash, last_totp_step FROM admin_credentials WHERE user_id = ?",
                adminId
        );
        assertThat(credRow.get("must_change_password")).isEqualTo(false);
        assertThat(credRow.get("password_changed_at")).isInstanceOf(Timestamp.class);
        assertThat(((Number) credRow.get("token_version")).longValue()).isEqualTo(1L);
        assertThat(credRow.get("last_totp_step")).isNotNull();
        assertThat(passwordEncoder.matches(newPassword, (String) credRow.get("password_hash"))).isTrue();

        // Reusing the SAME TOTP code with the new password & fresh session fails with 400 INVALID_CREDENTIALS
        mockMvc.perform(post("/api/v1/admin/auth/change-password")
                        .with(req -> {
                            req.setRemoteAddr("10.0.0.12");
                            return req;
                        })
                        .header("Authorization", "Bearer " + freshAccess)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "username", username,
                                "currentPassword", newPassword,
                                "newPassword", "AnotherStrong@789",
                                "totpCode", validCode
                        ))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_CREDENTIALS"))
                .andExpect(jsonPath("$.message").value("Invalid username, password or authentication code"));

        // Previous access token immediately fails with 401 TOKEN_REVOKED
        mockMvc.perform(get("/api/v1/admin/dashboard")
                        .header("Authorization", "Bearer " + initialTokens.accessToken()))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("TOKEN_REVOKED"));

        // Previous refresh token was revoked and cannot be refreshed
        mockMvc.perform(post("/api/v1/admin/auth/refresh")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("refreshToken", initialTokens.refreshToken()))))
                .andExpect(status().isUnauthorized());

        // Fresh token works on full admin dashboard
        mockMvc.perform(get("/api/v1/admin/dashboard")
                        .header("Authorization", "Bearer " + freshAccess))
                .andExpect(status().isOk());

        // Audit log written without any passwords or TOTP code
        List<Map<String, Object>> audits = jdbcTemplate.queryForList(
                "SELECT action, entity_type, metadata::text AS meta FROM audit_logs WHERE actor_user_id = ? AND action = 'ADMIN_PASSWORD_CHANGED'",
                adminId
        );
        assertThat(audits).hasSize(1);
        assertThat(audits.get(0).get("entity_type")).isEqualTo("admin_credentials");
        String meta = String.valueOf(audits.get(0).get("meta"));
        assertThat(meta)
                .contains(username)
                .doesNotContain(initialPassword)
                .doesNotContain(newPassword)
                .doesNotContain(validCode);
    }

    @Test
    @DisplayName("POST /api/v1/admin/auth/change-password returns 429 with Retry-After after 5 failed attempts")
    void changePasswordRateLimitsRepeatedFailures() throws Exception {
        String username = AdminTestSupport.nextUsername();
        long adminId = AdminTestSupport.createAdminUser(jdbcTemplate, username, "ACTIVE", false);
        createdUserIds.add(adminId);

        jdbcTemplate.update(
                "UPDATE admin_credentials SET password_hash = ?, totp_enabled = TRUE, totp_secret_encrypted = ? WHERE user_id = ?",
                passwordEncoder.encode("CurrentStrong@123"),
                totpEncryptionService.encrypt(totpService.generateSecret()),
                adminId
        );

        String accessToken = AdminTestSupport.generateAdminToken(jwtEncoder, issuer, adminAudience, adminId, 0L);

        for (int attempt = 1; attempt <= 5; attempt++) {
            mockMvc.perform(post("/api/v1/admin/auth/change-password")
                            .with(req -> {
                                req.setRemoteAddr("10.0.0.99");
                                return req;
                            })
                            .header("Authorization", "Bearer " + accessToken)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(objectMapper.writeValueAsString(Map.of(
                                    "username", username,
                                    "currentPassword", "WrongPass@123",
                                    "newPassword", "UpdatedStrong@456",
                                    "totpCode", "123456"
                            ))))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("INVALID_CREDENTIALS"));
        }

        mockMvc.perform(post("/api/v1/admin/auth/change-password")
                        .with(req -> {
                            req.setRemoteAddr("10.0.0.99");
                            return req;
                        })
                        .header("Authorization", "Bearer " + accessToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "username", username,
                                "currentPassword", "CurrentStrong@123",
                                "newPassword", "UpdatedStrong@456",
                                "totpCode", "123456"
                        ))))
                .andExpect(status().isTooManyRequests())
                .andExpect(header().exists("Retry-After"))
                .andExpect(jsonPath("$.code").value("TOO_MANY_REQUESTS"));
    }

    private String generateCurrentTotp(String base32Secret) throws Exception {
        long timeStep = System.currentTimeMillis() / 1000L / 30L;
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

    private long createAdminUserRowOnly(String status) {
        return jdbcTemplate.queryForObject(
                "INSERT INTO users (phone, role, status, created_at, updated_at) VALUES (?, CAST('ADMIN' AS user_role), CAST(? AS user_status), NOW(), NOW()) RETURNING id",
                Long.class,
                AdminTestSupport.nextPhoneNumber(),
                status
        );
    }
}
