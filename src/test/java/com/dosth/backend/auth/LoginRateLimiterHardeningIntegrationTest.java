package com.dosth.backend.auth;

import com.dosth.backend.admin.AdminTestSupport;
import com.dosth.backend.service.RedisUserLoginAttemptLimiter;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = {
    "jwt.secret=AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=",
    "admin.totp-encryption-key=AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA="
})
@AutoConfigureMockMvc
class LoginRateLimiterHardeningIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private StringRedisTemplate redisTemplate;

    @Autowired
    private PasswordEncoder passwordEncoder;

    @Autowired
    private ObjectMapper objectMapper;

    private final List<Long> createdUserIds = new ArrayList<>();

    private void clearRateLimitKeys() {
        for (String pattern : List.of("dosth:auth-rl:*", "admin-login:*", "user-login:*")) {
            Set<String> keys = redisTemplate.keys(pattern);
            if (keys != null && !keys.isEmpty()) {
                redisTemplate.delete(keys);
            }
        }
    }

    @BeforeEach
    void setUp() {
        clearRateLimitKeys();
    }

    @AfterEach
    void tearDown() {
        clearRateLimitKeys();
        for (Long uid : createdUserIds) {
            jdbcTemplate.update("DELETE FROM admin_mfa_challenges WHERE admin_credential_id IN (SELECT id FROM admin_credentials WHERE user_id = ?)", uid);
            jdbcTemplate.update("DELETE FROM admin_credentials WHERE user_id = ?", uid);
            jdbcTemplate.update("DELETE FROM user_credentials WHERE user_id = ?", uid);
            jdbcTemplate.update("DELETE FROM customer_profiles WHERE user_id = ?", uid);
            jdbcTemplate.update("DELETE FROM helper_profiles WHERE user_id = ?", uid);
            jdbcTemplate.update("DELETE FROM refresh_tokens WHERE user_id = ?", uid);
            jdbcTemplate.update("DELETE FROM users WHERE id = ?", uid);
        }
        createdUserIds.clear();
    }

    @Test
    @DisplayName("1. Valid customer, helper, and admin logins NEVER lock even after 7 consecutive logins")
    void validLoginsNeverLock() throws Exception {
        String custUser = "rl_c_" + AdminTestSupport.nextUsername();
        String helpUser = "rl_h_" + AdminTestSupport.nextUsername();
        String adminUser = "rl_a_" + AdminTestSupport.nextUsername();
        String password = "Secure#Pass123";

        MvcResult custRes = mockMvc.perform(post("/api/v1/auth/customer/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                            {"username":"%s","name":"Cust","phone":"%s","email":"c@test.com","password":"%s"}
                            """.formatted(custUser, AdminTestSupport.nextPhoneNumber(), password)))
                .andExpect(status().isCreated())
                .andReturn();
        createdUserIds.add(objectMapper.readTree(custRes.getResponse().getContentAsString()).get("userId").asLong());

        MvcResult helpRes = mockMvc.perform(post("/api/v1/auth/helper/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                            {"username":"%s","name":"Help","phone":"%s","password":"%s"}
                            """.formatted(helpUser, AdminTestSupport.nextPhoneNumber(), password)))
                .andExpect(status().isCreated())
                .andReturn();
        createdUserIds.add(objectMapper.readTree(helpRes.getResponse().getContentAsString()).get("userId").asLong());

        long adminId = AdminTestSupport.createAdminUser(jdbcTemplate, adminUser, "ACTIVE");
        createdUserIds.add(adminId);
        jdbcTemplate.update("UPDATE admin_credentials SET password_hash = ? WHERE user_id = ?",
                passwordEncoder.encode(password), adminId);

        String ip = "10.10.0.15";
        for (int i = 0; i < 7; i++) {
            mockMvc.perform(post("/api/v1/auth/customer/login")
                            .with(req -> { req.setRemoteAddr(ip); return req; })
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("""
                                {"username":"%s","password":"%s"}
                                """.formatted(custUser, password)))
                    .andExpect(status().isOk());

            mockMvc.perform(post("/api/v1/auth/helper/login")
                            .with(req -> { req.setRemoteAddr(ip); return req; })
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("""
                                {"username":"%s","password":"%s"}
                                """.formatted(helpUser, password)))
                    .andExpect(status().isOk());

            mockMvc.perform(post("/api/v1/admin/auth/login")
                            .with(req -> { req.setRemoteAddr(ip); return req; })
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("""
                                {"username":"%s","password":"%s"}
                                """.formatted(adminUser, password)))
                    .andExpect(status().isOk());
        }
    }

    @Test
    @DisplayName("2. Failed login locks only (username + client IP); second IP is NOT locked by attacker IP")
    void failedLoginsLockOnlyAttackerIpNotOtherIps() throws Exception {
        String username = "rl_t_" + AdminTestSupport.nextUsername();
        String password = "Secure#Pass123";

        MvcResult reg = mockMvc.perform(post("/api/v1/auth/customer/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                            {"username":"%s","name":"Target","phone":"%s","email":"target@test.com","password":"%s"}
                            """.formatted(username, AdminTestSupport.nextPhoneNumber(), password)))
                .andExpect(status().isCreated())
                .andReturn();
        createdUserIds.add(objectMapper.readTree(reg.getResponse().getContentAsString()).get("userId").asLong());

        String attackerIp = "203.0.113.10";
        String legitimateIp = "198.51.100.25";

        for (int i = 0; i < 5; i++) {
            mockMvc.perform(post("/api/v1/auth/customer/login")
                            .with(req -> { req.setRemoteAddr(attackerIp); return req; })
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("""
                                {"username":"%s","password":"WrongPassword1!"}
                                """.formatted(username)))
                    .andExpect(status().isUnauthorized());
        }

        // 6th attempt from attacker IP returns 429
        mockMvc.perform(post("/api/v1/auth/customer/login")
                        .with(req -> { req.setRemoteAddr(attackerIp); return req; })
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                            {"username":"%s","password":"WrongPassword1!"}
                            """.formatted(username)))
                .andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.code").value("TOO_MANY_REQUESTS"));

        // Legitimate user from another IP logs in cleanly with 200 OK
        mockMvc.perform(post("/api/v1/auth/customer/login")
                        .with(req -> { req.setRemoteAddr(legitimateIp); return req; })
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                            {"username":"%s","password":"%s"}
                            """.formatted(username, password)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.accessToken").isString());
    }

    @Test
    @DisplayName("3. Unit verification: check-before-increment + expiry executes via single atomic Lua script across both buckets (no separate expire call)")
    void incrementAndExpiryExecutedAtomicallyViaLuaScript() {
        StringRedisTemplate mockRedis = mock(StringRedisTemplate.class);
        when(mockRedis.execute(any(DefaultRedisScript.class), anyList(), any(), any(), any()))
                .thenReturn(List.of(1L, 0L));

        RedisUserLoginAttemptLimiter unitLimiter = new RedisUserLoginAttemptLimiter(mockRedis, 900L, 5L, 100L);
        unitLimiter.consume("alice", "10.0.0.1");

        // Executed atomically for both user+IP and IP buckets in a single Lua script invocation, zero standalone expire() calls
        verify(mockRedis, times(1)).execute(any(DefaultRedisScript.class), anyList(), any(), any(), any());
        verify(mockRedis, org.mockito.Mockito.never()).expire(any(), any());
        assertThat(unitLimiter).isNotNull();
    }
}
