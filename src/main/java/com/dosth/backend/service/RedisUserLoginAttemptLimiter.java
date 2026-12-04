package com.dosth.backend.service;

import com.dosth.backend.security.LoginRateLimitExceededException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

@Component
public class RedisUserLoginAttemptLimiter implements UserLoginAttemptLimiter {

    private static final Logger log =
            LoggerFactory.getLogger(RedisUserLoginAttemptLimiter.class);

    @SuppressWarnings("rawtypes")
    private static final DefaultRedisScript<List> INCREMENT_WITH_EXPIRY_SCRIPT = new DefaultRedisScript<>("""
            local count = redis.call('INCR', KEYS[1])
            local ttl = redis.call('TTL', KEYS[1])
            if ttl == -1 then
                redis.call('EXPIRE', KEYS[1], tonumber(ARGV[1]))
                ttl = tonumber(ARGV[1])
            end
            return {count, ttl}
            """, List.class);

    private static final DefaultRedisScript<Long> RESET_ON_SUCCESS_SCRIPT = new DefaultRedisScript<>("""
            redis.call('DEL', KEYS[1])
            local cur = tonumber(redis.call('GET', KEYS[2]) or '0')
            if cur > 1 then
                redis.call('DECR', KEYS[2])
            else
                redis.call('DEL', KEYS[2])
            end
            return 1
            """, Long.class);

    private final StringRedisTemplate redisTemplate;
    private final long windowSeconds;
    private final long maxAttemptsPerUsername;
    private final long maxAttemptsPerIp;

    public RedisUserLoginAttemptLimiter(
            StringRedisTemplate redisTemplate,
            @Value("${user-auth.login.window-seconds:900}") long windowSeconds,
            @Value("${user-auth.login.max-attempts-per-username:5}") long maxAttemptsPerUsername,
            @Value("${user-auth.login.max-attempts-per-ip:100}") long maxAttemptsPerIp
    ) {
        this.redisTemplate = redisTemplate;
        this.windowSeconds = windowSeconds;
        this.maxAttemptsPerUsername = maxAttemptsPerUsername;
        this.maxAttemptsPerIp = maxAttemptsPerIp;
    }

    @Override
    public void consume(String normalizedUsername, String clientIp) {
        String safeUsername = normalizedUsername != null ? normalizedUsername : "";
        String safeIp = clientIp != null ? clientIp : "unknown";

        String userKey = userBucketKey(safeUsername, safeIp);
        String ipKey = ipBucketKey(safeIp);

        try {
            long[] userState = incrementWithExpiryAtomic(userKey);
            long[] ipState = incrementWithExpiryAtomic(ipKey);

            if (userState[0] > maxAttemptsPerUsername) {
                throw new LoginRateLimitExceededException(userState[1] > 0 ? userState[1] : 1L);
            }

            if (ipState[0] > maxAttemptsPerIp) {
                throw new LoginRateLimitExceededException(ipState[1] > 0 ? ipState[1] : 1L);
            }

        } catch (LoginRateLimitExceededException ex) {
            throw ex;
        } catch (Exception ex) {
            log.error("Redis is unavailable for user login rate limiting: {}", ex.getMessage());
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Service temporarily unavailable");
        }
    }

    @Override
    public void recordSuccess(String normalizedUsername, String clientIp) {
        String safeUsername = normalizedUsername != null ? normalizedUsername : "";
        String safeIp = clientIp != null ? clientIp : "unknown";

        try {
            redisTemplate.execute(
                    RESET_ON_SUCCESS_SCRIPT,
                    List.of(userBucketKey(safeUsername, safeIp), ipBucketKey(safeIp))
            );
        } catch (Exception ex) {
            log.warn("Could not reset user login rate limiter after successful authentication: {}", ex.getMessage());
        }
    }

    String userBucketKey(String safeUsername, String safeIp) {
        return "user-login:user:" + sha256Hex(safeUsername + "\n" + safeIp);
    }

    String ipBucketKey(String safeIp) {
        return "user-login:ip:" + safeIp;
    }

    private long[] incrementWithExpiryAtomic(String key) {
        List<?> result = redisTemplate.execute(
                INCREMENT_WITH_EXPIRY_SCRIPT,
                List.of(key),
                String.valueOf(windowSeconds)
        );
        if (result == null || result.size() < 2) {
            throw new IllegalStateException("Unexpected Redis script result for user login rate limiter");
        }
        long count = ((Number) result.get(0)).longValue();
        long ttl = ((Number) result.get(1)).longValue();
        return new long[]{count, ttl};
    }

    private String sha256Hex(String input) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(input.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hash);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 algorithm unavailable", e);
        }
    }
}
