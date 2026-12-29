package com.dosth.backend.service;

import com.dosth.backend.service.RedisRateLimiter.Bucket;
import java.util.List;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

@Component
public class RedisLoginAttemptLimiter implements LoginAttemptLimiter {

    public static final String SURFACE_ADMIN_LOGIN = "admin-login";
    public static final String SURFACE_ADMIN_PWCHANGE = "admin-pwchange";

    private final RedisRateLimiter rateLimiter;
    private final long loginWindowSeconds;
    private final long loginMaxAttemptsPerUsername;
    private final long loginMaxAttemptsPerIp;
    private final long pwChangeWindowSeconds;
    private final long pwChangeMaxAttemptsPerUsername;
    private final long pwChangeMaxAttemptsPerIp;

    public RedisLoginAttemptLimiter(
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
                windowSeconds,
                maxAttemptsPerUsername,
                maxAttemptsPerIp
        );
    }

    @Autowired
    public RedisLoginAttemptLimiter(
            RedisRateLimiter rateLimiter,
            @Value("${admin.login.window-seconds:900}") long loginWindowSeconds,
            @Value("${admin.login.max-attempts-per-username:5}") long loginMaxAttemptsPerUsername,
            @Value("${admin.login.max-attempts-per-ip:20}") long loginMaxAttemptsPerIp,
            @Value("${auth.rate-limit.admin-pwchange.window-seconds:${admin.login.window-seconds:900}}") long pwChangeWindowSeconds,
            @Value("${auth.rate-limit.admin-pwchange.max-attempts-per-username:${admin.login.max-attempts-per-username:5}}") long pwChangeMaxAttemptsPerUsername,
            @Value("${auth.rate-limit.admin-pwchange.max-attempts-per-ip:${admin.login.max-attempts-per-ip:20}}") long pwChangeMaxAttemptsPerIp
    ) {
        this.rateLimiter = rateLimiter;
        this.loginWindowSeconds = loginWindowSeconds;
        this.loginMaxAttemptsPerUsername = loginMaxAttemptsPerUsername;
        this.loginMaxAttemptsPerIp = loginMaxAttemptsPerIp;
        this.pwChangeWindowSeconds = pwChangeWindowSeconds;
        this.pwChangeMaxAttemptsPerUsername = pwChangeMaxAttemptsPerUsername;
        this.pwChangeMaxAttemptsPerIp = pwChangeMaxAttemptsPerIp;
    }

    @Override
    public void consume(String normalizedUsername, String clientIp) {
        consume(SURFACE_ADMIN_LOGIN, normalizedUsername, clientIp);
    }

    @Override
    public void consume(String surface, String identifier, String clientIp) {
        String safeSurface = normalizeSurface(surface);
        String safeUsername = RedisRateLimiter.normalizeIdentifierForKey(identifier);
        String safeIp = normalizeIp(clientIp);

        long window = SURFACE_ADMIN_PWCHANGE.equals(safeSurface) ? pwChangeWindowSeconds : loginWindowSeconds;
        long maxUser = SURFACE_ADMIN_PWCHANGE.equals(safeSurface)
                ? pwChangeMaxAttemptsPerUsername
                : loginMaxAttemptsPerUsername;
        long maxIp = SURFACE_ADMIN_PWCHANGE.equals(safeSurface) ? pwChangeMaxAttemptsPerIp : loginMaxAttemptsPerIp;

        rateLimiter.checkFailClosed(
                List.of(
                        new Bucket(userBucketKey(safeSurface, safeUsername, safeIp), maxUser),
                        new Bucket(ipBucketKey(safeSurface, safeIp), maxIp)
                ),
                window,
                "Too many login attempts. Try again later."
        );
    }

    @Override
    public void recordSuccess(String normalizedUsername, String clientIp) {
        recordSuccess(SURFACE_ADMIN_LOGIN, normalizedUsername, clientIp);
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
        return userBucketKey(SURFACE_ADMIN_LOGIN, safeUsername, safeIp);
    }

    String userBucketKey(String surface, String safeUsername, String safeIp) {
        String normalizedId = RedisRateLimiter.normalizeIdentifierForKey(safeUsername);
        return RedisRateLimiter.bucketKey(surface, "user", normalizedId + "\n" + safeIp);
    }

    String ipBucketKey(String safeIp) {
        return ipBucketKey(SURFACE_ADMIN_LOGIN, safeIp);
    }

    String ipBucketKey(String surface, String safeIp) {
        return RedisRateLimiter.bucketKey(surface, "ip", safeIp);
    }

    private static String normalizeSurface(String surface) {
        return (surface == null || surface.isBlank()) ? SURFACE_ADMIN_LOGIN : surface.trim();
    }

    private static String normalizeIp(String clientIp) {
        return (clientIp == null || clientIp.isBlank()) ? "unknown" : clientIp.trim();
    }
}
