package com.dosth.backend.service;

import com.dosth.backend.service.RedisRateLimiter.Bucket;
import java.util.List;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

@Service
public class AuthRateLimitService {

    private final RedisRateLimiter rateLimiter;
    private final long registerWindowSeconds;
    private final long customerRegisterMaxAttemptsPerIp;
    private final long helperRegisterMaxAttemptsPerIp;
    private final long refreshWindowSeconds;
    private final long refreshMaxAttemptsPerIp;
    private final long adminMfaWindowSeconds;
    private final long adminMfaMaxAttemptsPerIp;

    public AuthRateLimitService(
            RedisRateLimiter rateLimiter,
            @Value("${auth.rate-limit.register.window-seconds:3600}") long registerWindowSeconds,
            @Value("${auth.rate-limit.register.customer.max-attempts-per-ip:${auth.rate-limit.register.max-attempts-per-ip:10}}")
            long customerRegisterMaxAttemptsPerIp,
            @Value("${auth.rate-limit.register.helper.max-attempts-per-ip:${auth.rate-limit.register.max-attempts-per-ip:10}}")
            long helperRegisterMaxAttemptsPerIp,
            @Value("${auth.rate-limit.refresh.window-seconds:900}") long refreshWindowSeconds,
            @Value("${auth.rate-limit.refresh.max-attempts-per-ip:60}") long refreshMaxAttemptsPerIp,
            @Value("${auth.rate-limit.admin-mfa.window-seconds:900}") long adminMfaWindowSeconds,
            @Value("${auth.rate-limit.admin-mfa.max-attempts-per-ip:10}") long adminMfaMaxAttemptsPerIp
    ) {
        this.rateLimiter = rateLimiter;
        this.registerWindowSeconds = registerWindowSeconds;
        this.customerRegisterMaxAttemptsPerIp = customerRegisterMaxAttemptsPerIp;
        this.helperRegisterMaxAttemptsPerIp = helperRegisterMaxAttemptsPerIp;
        this.refreshWindowSeconds = refreshWindowSeconds;
        this.refreshMaxAttemptsPerIp = refreshMaxAttemptsPerIp;
        this.adminMfaWindowSeconds = adminMfaWindowSeconds;
        this.adminMfaMaxAttemptsPerIp = adminMfaMaxAttemptsPerIp;
    }

    public void consumeCustomerRegister(String clientIp) {
        checkIpFailOpen("customer-register", clientIp, customerRegisterMaxAttemptsPerIp, registerWindowSeconds,
                "Too many registration attempts. Try again later.");
    }

    public void consumeHelperRegister(String clientIp) {
        checkIpFailOpen("helper-register", clientIp, helperRegisterMaxAttemptsPerIp, registerWindowSeconds,
                "Too many registration attempts. Try again later.");
    }

    public void consumeRefresh(String clientIp) {
        checkIpFailOpen("refresh", clientIp, refreshMaxAttemptsPerIp, refreshWindowSeconds,
                "Too many token refresh attempts. Try again later.");
    }

    public void consumeAdminMfa(String clientIp) {
        String safeIp = normalizeIp(clientIp);
        String key = RedisRateLimiter.bucketKey("admin-mfa", "ip", safeIp);
        rateLimiter.checkFailClosed(
                List.of(new Bucket(key, adminMfaMaxAttemptsPerIp)),
                adminMfaWindowSeconds,
                "Too many verification attempts. Try again later."
        );
    }

    private void checkIpFailOpen(
            String surface,
            String clientIp,
            long maxAttempts,
            long windowSeconds,
            String message
    ) {
        String safeIp = normalizeIp(clientIp);
        String key = RedisRateLimiter.bucketKey(surface, "ip", safeIp);
        rateLimiter.checkFailOpen(
                List.of(new Bucket(key, maxAttempts)),
                windowSeconds,
                surface,
                message
        );
    }

    private static String normalizeIp(String clientIp) {
        return (clientIp == null || clientIp.isBlank()) ? "unknown" : clientIp.trim();
    }
}
