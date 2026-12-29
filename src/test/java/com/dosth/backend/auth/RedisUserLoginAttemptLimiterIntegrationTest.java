package com.dosth.backend.auth;

import com.dosth.backend.security.LoginRateLimitExceededException;
import com.dosth.backend.service.RedisUserLoginAttemptLimiter;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest(properties = {
    "jwt.secret=AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=",
    "admin.totp-encryption-key=AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA="
})
class RedisUserLoginAttemptLimiterIntegrationTest {

    @Autowired
    private RedisUserLoginAttemptLimiter limiter;

    @Autowired
    private StringRedisTemplate redisTemplate;

    private final Set<String> keysToClean = new HashSet<>();

    private String randomUsername() {
        return "user_" + UUID.randomUUID().toString().replace("-", "");
    }

    private String randomIp() {
        return "192.168." + (int) (Math.random() * 250 + 1) + "." + (int) (Math.random() * 250 + 1);
    }

    private void trackKeysFor(String username, String ip) {
        if (username != null && ip != null) {
            keysToClean.add("dosth:auth-rl:user-login:user:" + sha256Hex(username + "\n" + ip));
        }
        if (ip != null) {
            keysToClean.add("dosth:auth-rl:user-login:ip:" + sha256Hex(ip));
        }
    }

    private String sha256Hex(String input) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(input.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hash);
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    @AfterEach
    void cleanUp() {
        if (!keysToClean.isEmpty()) {
            redisTemplate.delete(keysToClean);
            keysToClean.clear();
        }
    }

    @Test
    @DisplayName("1. User rate limit allows up to 5 attempts and 6th attempt throws LoginRateLimitExceededException")
    void testUserRateLimitEnforced() {
        String username = randomUsername();
        String ip = randomIp();
        trackKeysFor(username, ip);

        for (int i = 1; i <= 5; i++) {
            assertThatCode(() -> limiter.consume(username, ip))
                    .doesNotThrowAnyException();
        }

        assertThatThrownBy(() -> limiter.consume(username, ip))
                .isInstanceOf(LoginRateLimitExceededException.class)
                .satisfies(ex -> {
                    LoginRateLimitExceededException limitEx = (LoginRateLimitExceededException) ex;
                    assertThat(limitEx.getRetryAfterSeconds()).isGreaterThan(0).isLessThanOrEqualTo(900);
                });
    }

    @Test
    @DisplayName("2. Client IP rate limit allows configured attempts and exceeding it throws LoginRateLimitExceededException")
    void testIpRateLimitEnforced() {
        // Test with custom limiter instance with lower limit for IP testing
        RedisUserLoginAttemptLimiter customLimiter = new RedisUserLoginAttemptLimiter(
                redisTemplate, 900L, 5L, 3L
        );
        String ip = randomIp();
        trackKeysFor(null, ip);

        for (int i = 1; i <= 3; i++) {
            String user = randomUsername();
            trackKeysFor(user, ip);
            assertThatCode(() -> customLimiter.consume(user, ip))
                    .doesNotThrowAnyException();
        }

        String nextUser = randomUsername();
        trackKeysFor(nextUser, ip);
        assertThatThrownBy(() -> customLimiter.consume(nextUser, ip))
                .isInstanceOf(LoginRateLimitExceededException.class)
                .satisfies(ex -> {
                    LoginRateLimitExceededException limitEx = (LoginRateLimitExceededException) ex;
                    assertThat(limitEx.getRetryAfterSeconds()).isGreaterThan(0).isLessThanOrEqualTo(900);
                });
    }

    @Test
    @DisplayName("3. Rate limits for two distinct usernames are tracked independently")
    void testDistinctUsernamesIndependent() {
        String user1 = randomUsername();
        String user2 = randomUsername();
        String ip1 = randomIp();
        String ip2 = randomIp();
        trackKeysFor(user1, ip1);
        trackKeysFor(user2, ip2);

        for (int i = 1; i <= 5; i++) {
            limiter.consume(user1, ip1);
        }
        assertThatThrownBy(() -> limiter.consume(user1, ip1))
                .isInstanceOf(LoginRateLimitExceededException.class);

        assertThatCode(() -> limiter.consume(user2, ip2))
                .doesNotThrowAnyException();
    }

    @Test
    @DisplayName("4. Stored Redis key uses SHA-256 digest of username+IP with 'dosth:auth-rl:user-login:user:' prefix and does not contain raw username")
    void testKeyUsesSha256Digest() {
        String rawUsername = "sensitive_user_" + UUID.randomUUID();
        String ip = randomIp();
        trackKeysFor(rawUsername, ip);

        limiter.consume(rawUsername, ip);

        String expectedHash = sha256Hex(rawUsername + "\n" + ip);
        String expectedKey = "dosth:auth-rl:user-login:user:" + expectedHash;

        assertThat(redisTemplate.hasKey(expectedKey)).isTrue();
        assertThat(redisTemplate.hasKey("dosth:auth-rl:user-login:user:" + rawUsername)).isFalse();
        assertThat(redisTemplate.hasKey("dosth:auth-rl:user-login:ip:" + ip)).isFalse();
        assertThat(expectedKey).doesNotContain(rawUsername);
    }

    @Test
    @DisplayName("5. Existing counter without expiry receives TTL atomically on consume and count is incremented")
    void testExistingCounterWithoutExpiryReceivesTtl() {
        String username = randomUsername();
        String ip = randomIp();
        String userKey = "dosth:auth-rl:user-login:user:" + sha256Hex(username + "\n" + ip);
        trackKeysFor(username, ip);

        try {
            redisTemplate.opsForValue().set(userKey, "2");

            limiter.consume(username, ip);

            Long ttl = redisTemplate.getExpire(userKey, TimeUnit.SECONDS);
            assertThat(ttl).isNotNull().isGreaterThan(0L).isLessThanOrEqualTo(900L);

            String storedCount = redisTemplate.opsForValue().get(userKey);
            assertThat(storedCount).isEqualTo("3");
        } finally {
            redisTemplate.delete(userKey);
        }
    }

    @Test
    @DisplayName("6. Redis exception throws 503 SERVICE_UNAVAILABLE")
    void testRedisOutageThrows503() {
        // Instantiate limiter with a broken or null template to trigger catch block
        RedisUserLoginAttemptLimiter brokenLimiter = new RedisUserLoginAttemptLimiter(
                null, 900L, 5L, 100L
        );

        assertThatThrownBy(() -> brokenLimiter.consume("user", "127.0.0.1"))
                .isInstanceOf(ResponseStatusException.class)
                .satisfies(ex -> assertThat(((ResponseStatusException) ex).getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE));
    }
}
