package com.dosth.backend.auth;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.dosth.backend.admin.AdminTestSupport;
import com.dosth.backend.security.ClientIpResolver;
import com.dosth.backend.security.LoginRateLimitExceededException;
import com.dosth.backend.service.AuthRateLimitService;
import com.dosth.backend.service.RedisLoginAttemptLimiter;
import com.dosth.backend.service.RedisRateLimiter;
import com.dosth.backend.service.RedisUserLoginAttemptLimiter;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.web.server.ResponseStatusException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = {
        "jwt.secret=AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=",
        "admin.totp-encryption-key=AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA="
})
@AutoConfigureMockMvc
class AuthRateLimitHardeningIntegrationTest {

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

    @Autowired
    private JwtEncoder jwtEncoder;

    @Autowired
    private ClientIpResolver clientIpResolver;

    @Value("${jwt.issuer:dosth-backend}")
    private String issuer;

    @Value("${jwt.audience:dosth-admin}")
    private String adminAudience;

    private final List<Long> createdUserIds = new ArrayList<>();

    private void clearAuthRateLimitKeys() {
        for (String pattern : List.of("dosth:auth-rl:*", "admin-login:*", "user-login:*")) {
            Set<String> keys = redisTemplate.keys(pattern);
            if (keys != null && !keys.isEmpty()) {
                redisTemplate.delete(keys);
            }
        }
    }

    @BeforeEach
    void setUp() {
        clearAuthRateLimitKeys();
    }

    @AfterEach
    void tearDown() {
        clearAuthRateLimitKeys();
        for (Long uid : createdUserIds) {
            jdbcTemplate.update("DELETE FROM audit_logs WHERE actor_user_id = ?", uid);
            jdbcTemplate.update(
                    "DELETE FROM admin_mfa_challenges WHERE admin_credential_id IN (SELECT id FROM admin_credentials WHERE user_id = ?)",
                    uid
            );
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
    @DisplayName("1. Login 429 returns Retry-After >= 1 and TOO_MANY_REQUESTS ApiError JSON even with valid password once locked")
    void login429IncludesRetryAfterAndApiErrorShape() throws Exception {
        String username = "hl_lock_" + AdminTestSupport.nextUsername();
        String password = "Strong#Pass123";
        MvcResult reg = mockMvc.perform(post("/api/v1/auth/customer/register")
                        .with(req -> {
                            req.setRemoteAddr("198.51.100.1");
                            return req;
                        })
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"username":"%s","name":"Lock Test","phone":"%s","email":"%s@test.invalid","password":"%s"}
                                """.formatted(username, AdminTestSupport.nextPhoneNumber(), username, password)))
                .andExpect(status().isCreated())
                .andReturn();
        createdUserIds.add(objectMapper.readTree(reg.getResponse().getContentAsString()).get("userId").asLong());

        String ip = "198.51.100.10";
        for (int i = 0; i < 5; i++) {
            mockMvc.perform(post("/api/v1/auth/customer/login")
                            .with(req -> {
                                req.setRemoteAddr(ip);
                                return req;
                            })
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"username\":\"" + username + "\",\"password\":\"Wrong#Pass123\"}"))
                    .andExpect(status().isUnauthorized());
        }

        // 6th attempt even with CORRECT password is blocked with 429 before DB auth completes (no token issued)
        MvcResult blocked = mockMvc.perform(post("/api/v1/auth/customer/login")
                        .with(req -> {
                            req.setRemoteAddr(ip);
                            return req;
                        })
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"" + username + "\",\"password\":\"" + password + "\"}"))
                .andExpect(status().isTooManyRequests())
                .andExpect(header().exists("Retry-After"))
                .andExpect(jsonPath("$.status").value(429))
                .andExpect(jsonPath("$.code").value("TOO_MANY_REQUESTS"))
                .andExpect(jsonPath("$.message").value("Too many login attempts. Try again later."))
                .andExpect(jsonPath("$.accessToken").doesNotExist())
                .andReturn();

        long retryAfter = Long.parseLong(blocked.getResponse().getHeader("Retry-After"));
        assertThat(retryAfter).isGreaterThanOrEqualTo(1L).isLessThanOrEqualTo(900L);
    }

    @Test
    @DisplayName("2. Check-before-increment isolation: hammering a locked username never increments shared IP bucket or blocks valid users")
    void checkBeforeIncrementPreventsIpBucketPoisoning() {
        RedisLoginAttemptLimiter limiter = new RedisLoginAttemptLimiter(redisTemplate, 900L, 5L, 20L);
        String natIp = "203.0.113.50";
        String lockedUser = "locked_nat_" + UUID.randomUUID();
        String innocentUser = "innocent_nat_" + UUID.randomUUID();

        for (int i = 0; i < 5; i++) {
            limiter.consume(lockedUser, natIp);
        }

        // Attacker repeats 30 blocked attempts against lockedUser (> 20 IP cap!).
        // Check-before-increment MUST stop at user bucket without incrementing IP counter.
        for (int i = 0; i < 30; i++) {
            assertThatThrownBy(() -> limiter.consume(lockedUser, natIp))
                    .isInstanceOf(LoginRateLimitExceededException.class);
        }

        String ipKey = RedisRateLimiter.bucketKey(RedisLoginAttemptLimiter.SURFACE_ADMIN_LOGIN, "ip", natIp);
        assertThat(redisTemplate.opsForValue().get(ipKey)).isEqualTo("5");

        // Innocent user on same NAT IP must not be blocked or poisoned
        assertThatCode(() -> limiter.consume(innocentUser, natIp)).doesNotThrowAnyException();

        // Conversely, exhausting IP bucket across distinct users must NOT create/increment a fresh user bucket
        for (int i = 6; i < 20; i++) {
            limiter.consume("other_" + i + "_" + UUID.randomUUID(), natIp);
        }
        String freshUser = "fresh_nat_" + UUID.randomUUID();
        assertThatThrownBy(() -> limiter.consume(freshUser, natIp))
                .isInstanceOf(LoginRateLimitExceededException.class);

        String freshUserKey = RedisRateLimiter.bucketKey(
                RedisLoginAttemptLimiter.SURFACE_ADMIN_LOGIN, "user", freshUser + "\n" + natIp
        );
        assertThat(redisTemplate.hasKey(freshUserKey)).isFalse();
    }

    @Test
    @DisplayName("3. Separate surface buckets and change-password validation-before-limit behavior")
    void separateSurfaceBucketsAndChangePasswordValidationIsolation() throws Exception {
        String ip = "198.51.100.60";

        // Customer login IP exhaustion does NOT block helper login or registration
        RedisUserLoginAttemptLimiter userLimiter = new RedisUserLoginAttemptLimiter(redisTemplate, 900L, 5L, 3L);
        for (int i = 0; i < 3; i++) {
            userLimiter.consume(RedisUserLoginAttemptLimiter.SURFACE_CUSTOMER_LOGIN, "cust_" + i, ip);
        }
        assertThatThrownBy(() ->
                userLimiter.consume(RedisUserLoginAttemptLimiter.SURFACE_CUSTOMER_LOGIN, "cust_4", ip))
                .isInstanceOf(LoginRateLimitExceededException.class);

        assertThatCode(() ->
                userLimiter.consume(RedisUserLoginAttemptLimiter.SURFACE_HELPER_LOGIN, "helper_1", ip))
                .doesNotThrowAnyException();

        // Admin change-password validation error (weak newPassword) does NOT consume limiter budget,
        // and exhausting admin-pwchange does NOT block admin-login
        String adminUser = "pw_iso_" + AdminTestSupport.nextUsername();
        long adminId = AdminTestSupport.createAdminUser(jdbcTemplate, adminUser, "ACTIVE", false);
        createdUserIds.add(adminId);
        jdbcTemplate.update(
                "UPDATE admin_credentials SET password_hash = ? WHERE user_id = ?",
                passwordEncoder.encode("CurrentStrong@123"), adminId
        );
        String token = AdminTestSupport.generateAdminToken(jwtEncoder, issuer, adminAudience, adminId, 0L);

        for (int i = 0; i < 7; i++) {
            mockMvc.perform(post("/api/v1/admin/auth/change-password")
                            .with(req -> {
                                req.setRemoteAddr(ip);
                                return req;
                            })
                            .header("Authorization", "Bearer " + token)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(objectMapper.writeValueAsString(Map.of(
                                    "username", adminUser,
                                    "currentPassword", "CurrentStrong@123",
                                    "newPassword", "weak",
                                    "totpCode", "123456"
                            ))))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"));
        }

        // Now send 5 actual credential failures on change-password -> all 5 allowed before 6th hits 429
        for (int i = 0; i < 5; i++) {
            mockMvc.perform(post("/api/v1/admin/auth/change-password")
                            .with(req -> {
                                req.setRemoteAddr(ip);
                                return req;
                            })
                            .header("Authorization", "Bearer " + token)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(objectMapper.writeValueAsString(Map.of(
                                    "username", adminUser,
                                    "currentPassword", "WrongPass@123",
                                    "newPassword", "StrongNew@456",
                                    "totpCode", "123456"
                            ))))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("INVALID_CREDENTIALS"));
        }

        mockMvc.perform(post("/api/v1/admin/auth/change-password")
                        .with(req -> {
                            req.setRemoteAddr(ip);
                            return req;
                        })
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "username", adminUser,
                                "currentPassword", "WrongPass@123",
                                "newPassword", "StrongNew@456",
                                "totpCode", "123456"
                        ))))
                .andExpect(status().isTooManyRequests());

        // admin-login from the SAME IP is completely unaffected
        mockMvc.perform(post("/api/v1/admin/auth/login")
                        .with(req -> {
                            req.setRemoteAddr(ip);
                            return req;
                        })
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "username", adminUser,
                                "password", "CurrentStrong@123"
                        ))))
                .andExpect(status().isOk());
    }

    @Test
    @DisplayName("4. Identifier normalization shares rate-limit buckets across whitespace/case/phone variants")
    void identifierNormalizationSharesBucketAcrossVariants() {
        assertThat(RedisRateLimiter.normalizeIdentifierForKey(" 98765-43210 ")).isEqualTo("+919876543210");
        assertThat(RedisRateLimiter.normalizeIdentifierForKey("+91 98765 43210")).isEqualTo("+919876543210");
        assertThat(RedisRateLimiter.normalizeIdentifierForKey("919876543210")).isEqualTo("+919876543210");
        assertThat(RedisRateLimiter.normalizeIdentifierForKey("9876543210")).isEqualTo("+919876543210");
        assertThat(RedisRateLimiter.normalizeIdentifierForKey("  Alice.Admin  ")).isEqualTo("alice.admin");

        RedisUserLoginAttemptLimiter limiter = new RedisUserLoginAttemptLimiter(redisTemplate, 900L, 5L, 100L);
        String ip = "198.51.100.70";

        limiter.consume(RedisUserLoginAttemptLimiter.SURFACE_CUSTOMER_LOGIN, " 98765-43210 ", ip);
        limiter.consume(RedisUserLoginAttemptLimiter.SURFACE_CUSTOMER_LOGIN, "+91 98765 43210", ip);
        limiter.consume(RedisUserLoginAttemptLimiter.SURFACE_CUSTOMER_LOGIN, "9876543210", ip);
        limiter.consume(RedisUserLoginAttemptLimiter.SURFACE_CUSTOMER_LOGIN, "91-98765-43210", ip);
        limiter.consume(RedisUserLoginAttemptLimiter.SURFACE_CUSTOMER_LOGIN, "+919876543210", ip);

        assertThatThrownBy(() ->
                limiter.consume(RedisUserLoginAttemptLimiter.SURFACE_CUSTOMER_LOGIN, "98765 43210", ip))
                .isInstanceOf(LoginRateLimitExceededException.class);
    }

    @Test
    @DisplayName("5. Subsequent hits do NOT reset TTL, and window expiry unblocks subsequent requests")
    void ttlNotResetOnSubsequentHitsAndExpiresCleanly() throws Exception {
        RedisLoginAttemptLimiter shortLimiter = new RedisLoginAttemptLimiter(redisTemplate, 2L, 3L, 20L);
        String user = "ttl_user_" + UUID.randomUUID();
        String ip = "198.51.100.75";
        String userKey = RedisRateLimiter.bucketKey(
                RedisLoginAttemptLimiter.SURFACE_ADMIN_LOGIN, "user", user + "\n" + ip
        );

        shortLimiter.consume(user, ip);
        Long pttlFirst = redisTemplate.getExpire(userKey, TimeUnit.MILLISECONDS);
        assertThat(pttlFirst).isNotNull().isGreaterThan(0L).isLessThanOrEqualTo(2000L);

        Thread.sleep(600L);
        shortLimiter.consume(user, ip);
        Long pttlSecond = redisTemplate.getExpire(userKey, TimeUnit.MILLISECONDS);
        assertThat(pttlSecond).isNotNull().isLessThan(pttlFirst);

        shortLimiter.consume(user, ip);
        assertThatThrownBy(() -> shortLimiter.consume(user, ip))
                .isInstanceOf(LoginRateLimitExceededException.class);

        Thread.sleep(1700L);
        assertThatCode(() -> shortLimiter.consume(user, ip)).doesNotThrowAnyException();
    }

    @Test
    @DisplayName("6. Register (10/3600s customer & helper separate) and Refresh (60/900s) enforce 429 with Retry-After")
    void registerAndRefreshRateLimitsEnforced() throws Exception {
        String regIp = "198.51.100.80";

        // Customer register allows 10 per IP, 11th hits 429
        for (int i = 0; i < 10; i++) {
            mockMvc.perform(post("/api/v1/auth/customer/register")
                            .with(req -> {
                                req.setRemoteAddr(regIp);
                                return req;
                            })
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("""
                                    {"username":"cust_%d","name":"Test User","phone":"%s","email":"not-an-email","password":"Strong#Pass123"}
                                    """.formatted(i, AdminTestSupport.nextPhoneNumber())))
                    .andExpect(status().isBadRequest());
        }
        mockMvc.perform(post("/api/v1/auth/customer/register")
                        .with(req -> {
                            req.setRemoteAddr(regIp);
                            return req;
                        })
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"username":"cust_11","name":"Test User","phone":"%s","email":"not-an-email","password":"Strong#Pass123"}
                                """.formatted(AdminTestSupport.nextPhoneNumber())))
                .andExpect(status().isTooManyRequests())
                .andExpect(header().exists("Retry-After"))
                .andExpect(jsonPath("$.code").value("TOO_MANY_REQUESTS"));

        // Helper register on the SAME IP still has its own 10-request budget
        for (int i = 0; i < 10; i++) {
            mockMvc.perform(post("/api/v1/auth/helper/register")
                            .with(req -> {
                                req.setRemoteAddr(regIp);
                                return req;
                            })
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("""
                                    {"username":"help_%d","name":"Test Helper","phone":"12345","password":"Strong#Pass123"}
                                    """.formatted(i)))
                    .andExpect(status().isBadRequest());
        }
        mockMvc.perform(post("/api/v1/auth/helper/register")
                        .with(req -> {
                            req.setRemoteAddr(regIp);
                            return req;
                        })
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"username":"help_11","name":"Test Helper","phone":"12345","password":"Strong#Pass123"}
                                """))
                .andExpect(status().isTooManyRequests())
                .andExpect(header().exists("Retry-After"))
                .andExpect(jsonPath("$.code").value("TOO_MANY_REQUESTS"));

        // Refresh allows 60 per IP, 61st hits 429
        String refreshIp = "198.51.100.81";
        for (int i = 0; i < 60; i++) {
            mockMvc.perform(post("/api/v1/auth/refresh")
                            .with(req -> {
                                req.setRemoteAddr(refreshIp);
                                return req;
                            })
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"refreshToken\":\"invalid-refresh-token\"}"))
                    .andExpect(status().isUnauthorized());
        }
        mockMvc.perform(post("/api/v1/auth/refresh")
                        .with(req -> {
                            req.setRemoteAddr(refreshIp);
                            return req;
                        })
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"refreshToken\":\"invalid-refresh-token\"}"))
                .andExpect(status().isTooManyRequests())
                .andExpect(header().exists("Retry-After"))
                .andExpect(jsonPath("$.code").value("TOO_MANY_REQUESTS"));
    }

    @Test
    @DisplayName("7. Admin MFA endpoints enforce 10/900s per IP and preserve 401 below the limit")
    void adminMfaEndpointsRateLimitedAcrossSurface() throws Exception {
        String mfaIp = "198.51.100.85";

        for (int i = 0; i < 3; i++) {
            mockMvc.perform(post("/api/v1/admin/auth/totp/enroll")
                            .with(req -> {
                                req.setRemoteAddr(mfaIp);
                                return req;
                            })
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"challenge\":\"invalid-enroll-challenge\"}"))
                    .andExpect(status().isUnauthorized());

            mockMvc.perform(post("/api/v1/admin/auth/totp/enroll/verify")
                            .with(req -> {
                                req.setRemoteAddr(mfaIp);
                                return req;
                            })
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"challenge\":\"invalid-enroll-challenge\",\"code\":\"123456\"}"))
                    .andExpect(status().isUnauthorized());

            mockMvc.perform(post("/api/v1/admin/auth/totp/verify")
                            .with(req -> {
                                req.setRemoteAddr(mfaIp);
                                return req;
                            })
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"challenge\":\"invalid-login-challenge\",\"code\":\"123456\"}"))
                    .andExpect(status().isUnauthorized());
        }

        // 10th attempt on /recovery/verify still reaches auth service -> 401
        mockMvc.perform(post("/api/v1/admin/auth/recovery/verify")
                        .with(req -> {
                            req.setRemoteAddr(mfaIp);
                            return req;
                        })
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"challenge\":\"invalid-login-challenge\",\"recoveryCode\":\"RECOVERY1234\"}"))
                .andExpect(status().isUnauthorized());

        // 11th attempt on any MFA endpoint -> 429 + Retry-After
        mockMvc.perform(post("/api/v1/admin/auth/totp/verify")
                        .with(req -> {
                            req.setRemoteAddr(mfaIp);
                            return req;
                        })
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"challenge\":\"invalid-login-challenge\",\"code\":\"123456\"}"))
                .andExpect(status().isTooManyRequests())
                .andExpect(header().exists("Retry-After"))
                .andExpect(jsonPath("$.code").value("TOO_MANY_REQUESTS"));
    }

    @Test
    @DisplayName("8. Redis outage is fail-closed (503) for login/MFA and fail-open with WARN for register/refresh")
    void redisOutageFailClosedVsFailOpenBehavior() {
        StringRedisTemplate brokenRedis = mock(StringRedisTemplate.class);
        when(brokenRedis.execute(any(), anyList(), any(Object[].class)))
                .thenThrow(new RedisConnectionFailureException("Redis connection refused"));

        RedisRateLimiter rateLimiter = new RedisRateLimiter(brokenRedis);
        RedisLoginAttemptLimiter adminLimiter = new RedisLoginAttemptLimiter(
                rateLimiter, 900L, 5L, 20L, 900L, 5L, 20L
        );
        RedisUserLoginAttemptLimiter userLimiter = new RedisUserLoginAttemptLimiter(
                rateLimiter, 900L, 5L, 100L, 100L, 100L
        );
        AuthRateLimitService authRateLimitService = new AuthRateLimitService(
                rateLimiter, 3600L, 10L, 10L, 900L, 60L, 900L, 10L
        );

        assertThatThrownBy(() -> adminLimiter.consume("admin", "10.0.0.1"))
                .isInstanceOf(ResponseStatusException.class)
                .satisfies(ex -> assertThat(((ResponseStatusException) ex).getStatusCode())
                        .isEqualTo(HttpStatus.SERVICE_UNAVAILABLE));

        assertThatThrownBy(() -> userLimiter.consume(
                RedisUserLoginAttemptLimiter.SURFACE_CUSTOMER_LOGIN, "alice", "10.0.0.1"))
                .isInstanceOf(ResponseStatusException.class)
                .satisfies(ex -> assertThat(((ResponseStatusException) ex).getStatusCode())
                        .isEqualTo(HttpStatus.SERVICE_UNAVAILABLE));

        assertThatThrownBy(() -> authRateLimitService.consumeAdminMfa("10.0.0.1"))
                .isInstanceOf(ResponseStatusException.class)
                .satisfies(ex -> assertThat(((ResponseStatusException) ex).getStatusCode())
                        .isEqualTo(HttpStatus.SERVICE_UNAVAILABLE));

        Logger rateLimiterLogger = (Logger) LoggerFactory.getLogger(RedisRateLimiter.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        rateLimiterLogger.addAppender(appender);
        try {
            assertThatCode(() -> authRateLimitService.consumeCustomerRegister("10.0.0.1"))
                    .doesNotThrowAnyException();
            assertThatCode(() -> authRateLimitService.consumeHelperRegister("10.0.0.1"))
                    .doesNotThrowAnyException();
            assertThatCode(() -> authRateLimitService.consumeRefresh("10.0.0.1"))
                    .doesNotThrowAnyException();

            long warnCount = appender.list.stream()
                    .filter(event -> event.getLevel() == Level.WARN)
                    .filter(event -> event.getFormattedMessage().contains("fail-open"))
                    .count();
            assertThat(warnCount).isEqualTo(3L);
        } finally {
            rateLimiterLogger.detachAppender(appender);
        }
    }

    @Test
    @DisplayName("9. Spoofed X-Forwarded-For headers are ignored by ClientIpResolver and default forward-headers-strategy=none")
    void spoofedXForwardedForIgnoredByDefault() throws Exception {
        MockHttpServletRequest mockReq = new MockHttpServletRequest();
        mockReq.setRemoteAddr("198.51.100.88");
        mockReq.addHeader("X-Forwarded-For", "1.2.3.4");
        assertThat(clientIpResolver.resolve(mockReq)).isEqualTo("198.51.100.88");

        String realIp = "198.51.100.88";
        for (int i = 1; i <= 5; i++) {
            String spoofed = "203.0.113." + i;
            mockMvc.perform(post("/api/v1/auth/helper/login")
                            .with(req -> {
                                req.setRemoteAddr(realIp);
                                return req;
                            })
                            .header("X-Forwarded-For", spoofed)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"username\":\"spoof_target\",\"password\":\"Wrong#Pass123\"}"))
                    .andExpect(status().isUnauthorized());
        }

        // 6th attempt with a fresh spoofed X-Forwarded-For still hits 429 on real remoteAddr
        mockMvc.perform(post("/api/v1/auth/helper/login")
                        .with(req -> {
                            req.setRemoteAddr(realIp);
                            return req;
                        })
                        .header("X-Forwarded-For", "203.0.113.99")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"spoof_target\",\"password\":\"Wrong#Pass123\"}"))
                .andExpect(status().isTooManyRequests())
                .andExpect(header().exists("Retry-After"))
                .andExpect(jsonPath("$.code").value("TOO_MANY_REQUESTS"));
    }
}
