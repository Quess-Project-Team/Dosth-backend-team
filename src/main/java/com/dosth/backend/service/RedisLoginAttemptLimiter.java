package com.dosth.backend.service;

import com.dosth.backend.security.LoginRateLimitExceededException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.HexFormat;
import java.util.concurrent.TimeUnit;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

@Component
public class RedisLoginAttemptLimiter implements LoginAttemptLimiter {

    private static final Logger log =
            LoggerFactory.getLogger(RedisLoginAttemptLimiter.class);

    private final StringRedisTemplate redisTemplate;
    private final long windowSeconds;
    private final long maxAttemptsPerUsername;
    private final long maxAttemptsPerIp;

    public RedisLoginAttemptLimiter(
            StringRedisTemplate redisTemplate,
            @Value("${admin.login.window-seconds:900}") long windowSeconds,
            @Value("${admin.login.max-attempts-per-username:5}") long maxAttemptsPerUsername,
            @Value("${admin.login.max-attempts-per-ip:20}") long maxAttemptsPerIp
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

        String userKey = "admin-login:user:" + sha256Hex(safeUsername);
        String ipKey = "admin-login:ip:" + safeIp;

        try {
            long userAttempts = incrementWithExpiry(userKey);
            long ipAttempts = incrementWithExpiry(ipKey);

            if (userAttempts > maxAttemptsPerUsername) {
                long retryAfter = getRemainingTtl(userKey);
                throw new LoginRateLimitExceededException(retryAfter);
            }

            if (ipAttempts > maxAttemptsPerIp) {
                long retryAfter = getRemainingTtl(ipKey);
                throw new LoginRateLimitExceededException(retryAfter);
            }

        } catch (LoginRateLimitExceededException ex) {
            throw ex;
        } catch (Exception ex) {
            log.error("Redis is unavailable for login rate limiting: {}", ex.getMessage());
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Service temporarily unavailable");
        }
    }

    private long incrementWithExpiry(String key) {
        Long count = redisTemplate.opsForValue().increment(key);
        Long ttl = redisTemplate.getExpire(key, TimeUnit.SECONDS);
        if (ttl == null || ttl < 0) {
            redisTemplate.expire(key, Duration.ofSeconds(windowSeconds));
        }
        return count == null ? 0L : count;
    }

    private long getRemainingTtl(String key) {
        Long ttl = redisTemplate.getExpire(key, TimeUnit.SECONDS);
        return (ttl != null && ttl > 0) ? ttl : 1L;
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
