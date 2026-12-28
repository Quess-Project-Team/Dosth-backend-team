package com.dosth.backend.service;

import com.dosth.backend.service.RedisRateLimiter.Bucket;
import java.util.List;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

@Component
public class RedisUserLoginAttemptLimiter implements UserLoginAttemptLimiter {

    public static final String SURFACE_CUSTOMER_LOGIN = "customer-login";
    public static final String SURFACE_HELPER_LOGIN = "helper-login";
    public static final String SURFACE_DEFAULT = "user-login";

    private final RedisRateLimiter rateLimiter;
    private final long windowSeconds;
    private final long maxAttemptsPerUsername;
    private final long defaultMaxAttemptsPerIp;
    private final long customerMaxAttemptsPerIp;
    private final long helperMaxAttemptsPerIp;

    public RedisUserLoginAttemptLimiter(
            StringRedisTemplate redisTemplate,
            long windowSeconds,
            long maxAttemptsPerUsername,
            long maxAttemptsPerIp
    ) {
        this(
                new RedisRateLimiter(redisTemplate),
                windowSeconds,
                maxAttemptsPerUsername,
                maxAttemptsPerIp,
                maxAttemptsPerIp,
                maxAttemptsPerIp
        );
    }

    @Autowired
    public RedisUserLoginAttemptLimiter(
            RedisRateLimiter rateLimiter,
            @Value("${user-auth.login.window-seconds:900}") long windowSeconds,
            @Value("${user-auth.login.max-attempts-per-username:5}") long maxAttemptsPerUsername,
            @Value("${user-auth.login.max-attempts-per-ip:100}") long defaultMaxAttemptsPerIp,
            @Value("${user-auth.login.customer.max-attempts-per-ip:${user-auth.login.max-attempts-per-ip:100}}")
            long customerMaxAttemptsPerIp,
            @Value("${user-auth.login.helper.max-attempts-per-ip:${user-auth.login.max-attempts-per-ip:100}}")
            long helperMaxAttemptsPerIp
    ) {
        this.rateLimiter = rateLimiter;
        this.windowSeconds = windowSeconds;
        this.maxAttemptsPerUsername = maxAttemptsPerUsername;
        this.defaultMaxAttemptsPerIp = defaultMaxAttemptsPerIp;
        this.customerMaxAttemptsPerIp = customerMaxAttemptsPerIp;
        this.helperMaxAttemptsPerIp = helperMaxAttemptsPerIp;
    }

    @Override
    public void consume(String normalizedUsername, String clientIp) {
        consume(SURFACE_DEFAULT, normalizedUsername, clientIp);
    }

    @Override
    public void consume(String surface, String identifier, String clientIp) {
        String safeSurface = normalizeSurface(surface);
        String safeUsername = RedisRateLimiter.normalizeIdentifierForKey(identifier);
        String safeIp = normalizeIp(clientIp);
        long maxIp = maxIpForSurface(safeSurface);

        rateLimiter.checkFailClosed(
                List.of(
                        new Bucket(userBucketKey(safeSurface, safeUsername, safeIp), maxAttemptsPerUsername),
                        new Bucket(ipBucketKey(safeSurface, safeIp), maxIp)
                ),
                windowSeconds,
                "Too many login attempts. Try again later."
        );
    }

    @Override
    public void recordSuccess(String normalizedUsername, String clientIp) {
        recordSuccess(SURFACE_DEFAULT, normalizedUsername, clientIp);
    }

    @Override
    public void recordSuccess(String surface, String identifier, String clientIp) {
        String safeSurface = normalizeSurface(surface);
        String safeUsername = RedisRateLimiter.normalizeIdentifierForKey(identifier);
        String safeIp = normalizeIp(clientIp);

        rateLimiter.resetUserAndIpOnSuccess(
                userBucketKey(safeSurface, safeUsername, safeIp),
                ipBucketKey(safeSurface, safeIp)
        );
    }

    String userBucketKey(String safeUsername, String safeIp) {
        return userBucketKey(SURFACE_DEFAULT, safeUsername, safeIp);
    }

    String userBucketKey(String surface, String safeUsername, String safeIp) {
        String normalizedId = RedisRateLimiter.normalizeIdentifierForKey(safeUsername);
        return RedisRateLimiter.bucketKey(surface, "user", normalizedId + "\n" + safeIp);
    }

    String ipBucketKey(String safeIp) {
        return ipBucketKey(SURFACE_DEFAULT, safeIp);
    }

    String ipBucketKey(String surface, String safeIp) {
        return RedisRateLimiter.bucketKey(surface, "ip", safeIp);
    }

    private long maxIpForSurface(String surface) {
        if (SURFACE_CUSTOMER_LOGIN.equals(surface)) {
            return customerMaxAttemptsPerIp;
        }
        if (SURFACE_HELPER_LOGIN.equals(surface)) {
            return helperMaxAttemptsPerIp;
        }
        return defaultMaxAttemptsPerIp;
    }

    private static String normalizeSurface(String surface) {
        return (surface == null || surface.isBlank()) ? SURFACE_DEFAULT : surface.trim();
    }

    private static String normalizeIp(String clientIp) {
        return (clientIp == null || clientIp.isBlank()) ? "unknown" : clientIp.trim();
    }
}
