package com.dosth.backend.service;

import com.dosth.backend.security.LoginRateLimitExceededException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

@Component
public class RedisRateLimiter {

    private static final Logger log = LoggerFactory.getLogger(RedisRateLimiter.class);

    public static final String KEY_PREFIX = "dosth:auth-rl:";

    private static final Pattern PHONE_LIKE_PATTERN = Pattern.compile("^[+]?[0-9\\s()-]+$");
    private static final Pattern INDIAN_10_DIGIT_PATTERN = Pattern.compile("^[6-9][0-9]{9}$");
    private static final Pattern INDIAN_12_DIGIT_PATTERN = Pattern.compile("^91[6-9][0-9]{9}$");

    /**
     * Checks every bucket in KEYS[1..N] against ARGV[2..N+1] BEFORE incrementing any bucket.
     * Returns {1, 0} when allowed (setting window EXPIRE ARGV[1] only when ttl == -1),
     * or {0, maxRemainingTtl} when any bucket has reached its cap.
     */
    @SuppressWarnings("rawtypes")
    private static final DefaultRedisScript<List> CHECK_AND_CONSUME_SCRIPT = new DefaultRedisScript<>("""
            local window = tonumber(ARGV[1])
            local n = #KEYS
            local blocked = 0
            local maxTtl = 0
            for i = 1, n do
                local maxAllowed = tonumber(ARGV[i + 1])
                local cur = tonumber(redis.call('GET', KEYS[i]) or '0')
                if cur >= maxAllowed then
                    local ttl = redis.call('TTL', KEYS[i])
                    if ttl == -1 then
                        redis.call('EXPIRE', KEYS[i], window)
                        ttl = window
                    elseif ttl == -2 then
                        ttl = window
                    end
                    if ttl < 1 then
                        ttl = 1
                    end
                    if blocked == 0 or ttl > maxTtl then
                        maxTtl = ttl
                    end
                    blocked = 1
                end
            end
            if blocked == 1 then
                return {0, maxTtl}
            end
            for i = 1, n do
                redis.call('INCR', KEYS[i])
                local ttl = redis.call('TTL', KEYS[i])
                if ttl == -1 then
                    redis.call('EXPIRE', KEYS[i], window)
                end
            end
            return {1, 0}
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

    public RedisRateLimiter(StringRedisTemplate redisTemplate) {
        this.redisTemplate = redisTemplate;
    }

    public record Bucket(String key, long maxAttempts) {
    }

    /**
     * Checks and consumes one attempt across all buckets atomically (fail-closed -> HTTP 503 on Redis error).
     */
    public void checkFailClosed(List<Bucket> buckets, long windowSeconds, String exceededMessage) {
        try {
            checkAndConsumeAtomic(buckets, windowSeconds, exceededMessage);
        } catch (LoginRateLimitExceededException ex) {
            throw ex;
        } catch (Exception ex) {
            log.error("Redis is unavailable for rate limiting: {}", ex.getMessage());
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Service temporarily unavailable");
        }
    }

    /**
     * Checks and consumes one attempt across all buckets atomically (fail-open with WARN on Redis error).
     */
    public void checkFailOpen(List<Bucket> buckets, long windowSeconds, String surface, String exceededMessage) {
        try {
            checkAndConsumeAtomic(buckets, windowSeconds, exceededMessage);
        } catch (LoginRateLimitExceededException ex) {
            throw ex;
        } catch (Exception ex) {
            log.warn("Redis unavailable for fail-open rate limit surface={}, allowing request: {}",
                    surface, ex.getMessage());
        }
    }

    /**
     * Resets the per-user key and decrements the per-IP counter after a successful authentication.
     */
    public void resetUserAndIpOnSuccess(String userKey, String ipKey) {
        try {
            redisTemplate.execute(RESET_ON_SUCCESS_SCRIPT, List.of(userKey, ipKey));
        } catch (Exception ex) {
            log.warn("Could not reset rate limiter after successful authentication: {}", ex.getMessage());
        }
    }

    public static String bucketKey(String surface, String kind, String rawValue) {
        String safeSurface = sanitizeSegment(surface);
        String safeKind = sanitizeSegment(kind);
        String safeValue = rawValue != null ? rawValue : "";
        return KEY_PREFIX + safeSurface + ":" + safeKind + ":" + sha256Hex(safeValue);
    }

    /**
     * Normalizes a login identifier strictly for rate-limit bucketing (never alters DB auth lookups).
     * Trims and lowercases with Locale.ROOT; for phone-like inputs strips spaces/dashes/parens
     * and canonicalizes Indian 10-digit numbers to +91XXXXXXXXXX.
     */
    public static String normalizeIdentifierForKey(String rawIdentifier) {
        if (rawIdentifier == null) {
            return "";
        }
        String trimmed = rawIdentifier.trim().toLowerCase(Locale.ROOT);
        if (trimmed.isEmpty()) {
            return "";
        }
        if (PHONE_LIKE_PATTERN.matcher(trimmed).matches()) {
            String stripped = trimmed.replaceAll("[\\s()-]", "");
            String digitsOnly = stripped.startsWith("+") ? stripped.substring(1) : stripped;
            if (digitsOnly.length() >= 6) {
                if (INDIAN_10_DIGIT_PATTERN.matcher(stripped).matches()) {
                    return "+91" + stripped;
                }
                if (INDIAN_12_DIGIT_PATTERN.matcher(stripped).matches()) {
                    return "+" + stripped;
                }
                return stripped;
            }
        }
        return trimmed;
    }

    public static String sha256Hex(String input) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(input.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hash);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 algorithm unavailable", e);
        }
    }

    private void checkAndConsumeAtomic(List<Bucket> buckets, long windowSeconds, String exceededMessage) {
        if (redisTemplate == null) {
            throw new IllegalStateException("Redis template is not configured");
        }
        if (buckets == null || buckets.isEmpty()) {
            return;
        }
        List<String> keys = new ArrayList<>(buckets.size());
        Object[] args = new Object[buckets.size() + 1];
        args[0] = String.valueOf(Math.max(1L, windowSeconds));
        for (int i = 0; i < buckets.size(); i++) {
            Bucket bucket = buckets.get(i);
            keys.add(bucket.key());
            args[i + 1] = String.valueOf(bucket.maxAttempts());
        }

        List<?> result = redisTemplate.execute(CHECK_AND_CONSUME_SCRIPT, keys, args);
        if (result == null || result.size() < 2) {
            throw new IllegalStateException("Unexpected Redis script result for rate limiter");
        }
        long allowed = ((Number) result.get(0)).longValue();
        long retryAfter = ((Number) result.get(1)).longValue();
        if (allowed == 0L) {
            long boundedRetryAfter = Math.max(1L, retryAfter);
            throw exceededMessage != null
                    ? new LoginRateLimitExceededException(boundedRetryAfter, exceededMessage)
                    : new LoginRateLimitExceededException(boundedRetryAfter);
        }
    }

    private static String sanitizeSegment(String segment) {
        if (segment == null || segment.isBlank()) {
            return "default";
        }
        return segment.trim().toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9_-]", "-");
    }
}
