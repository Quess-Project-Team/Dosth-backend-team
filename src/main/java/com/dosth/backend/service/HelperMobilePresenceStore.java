package com.dosth.backend.service;

import com.dosth.backend.common.exception.ApiException;
import com.dosth.backend.config.HelperMobileProperties;
import com.dosth.backend.dto.HelperMobileDtos.Location;
import com.dosth.backend.dto.HelperMobileDtos.LocationRequest;
import java.time.Instant;
import java.nio.charset.StandardCharsets;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.springframework.data.redis.core.RedisCallback;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

@Component
public class HelperMobilePresenceStore {
    public record Presence(boolean online, Instant expiresAt, Location location) {}

    private static final DefaultRedisScript<Long> ONLINE = new DefaultRedisScript<>("""
            redis.call('HSET',KEYS[1],'online','1','expires_at',ARGV[1])
            redis.call('PEXPIRE',KEYS[1],ARGV[2])
            return 1
            """, Long.class);
    private static final DefaultRedisScript<Long> LOCATION = new DefaultRedisScript<>("""
            if redis.call('HGET',KEYS[1],'online') ~= '1' then return 0 end
            local previous=redis.call('HGET',KEYS[1],'captured_at')
            if previous and tonumber(previous)>tonumber(ARGV[4]) then return -1 end
            redis.call('HSET',KEYS[1],'latitude',ARGV[1],'longitude',ARGV[2],'accuracy',ARGV[3],
                'captured_at',ARGV[4],'received_at',ARGV[5],'expires_at',ARGV[6])
            redis.call('PEXPIRE',KEYS[1],ARGV[7])
            return 1
            """, Long.class);
    private final StringRedisTemplate redis;
    private final HelperMobileProperties properties;

    public HelperMobilePresenceStore(StringRedisTemplate redis, HelperMobileProperties properties) {
        this.redis = redis; this.properties = properties;
    }

    public Presence read(long id, Instant now) {
        try {
            Map<Object, Object> values = redis.opsForHash().entries(key(id));
            return decode(values, now);
        } catch (RuntimeException e) { throw unavailable(); }
    }

    /** Reads a page of presence hashes in one Redis pipeline instead of one request per Helper. */
    public Map<Long, Presence> readAll(Collection<Long> helperIds, Instant now) {
        if (helperIds == null || helperIds.isEmpty()) return Map.of();
        List<Long> ids = helperIds.stream().filter(Objects::nonNull).distinct().toList();
        if (ids.isEmpty()) return Map.of();
        try {
            List<Object> values = redis.executePipelined((RedisCallback<Object>) connection -> {
                for (long id : ids) {
                    byte[] keyBytes = redis.getStringSerializer().serialize(key(id));
                    connection.hashCommands().hGetAll(keyBytes);
                }
                return null;
            });
            if (values == null || values.size() != ids.size()) throw unavailable();
            Map<Long, Presence> result = new LinkedHashMap<>();
            for (int index = 0; index < ids.size(); index++) {
                result.put(ids.get(index), decode(normalize(values.get(index)), now));
            }
            return Map.copyOf(result);
        } catch (RuntimeException e) { throw unavailable(); }
    }

    private Presence decode(Map<Object, Object> values, Instant now) {
        if (values.isEmpty()) return new Presence(false, null, null);
        Instant expires = time(values, "expires_at");
        if (!"1".equals(values.get("online")) || !expires.isAfter(now)) return new Presence(false, null, null);
        Location location = null;
        if (values.containsKey("captured_at")) {
            Instant captured = time(values, "captured_at");
            location = new Location(number(values, "latitude"), number(values, "longitude"),
                    number(values, "accuracy"), captured, time(values, "received_at"),
                    HelperLocationFreshness.freshUntil(captured, now, properties.locationMaxAge()));
        }
        return new Presence(true, expires, location);
    }

    private static Map<Object, Object> normalize(Object value) {
        if (!(value instanceof Map<?, ?> map)) throw new IllegalStateException("Invalid Redis presence response");
        Map<Object, Object> normalized = new LinkedHashMap<>();
        map.forEach((key, item) -> normalized.put(text(key), text(item)));
        return normalized;
    }

    private static String text(Object value) {
        if (value instanceof byte[] bytes) return new String(bytes, StandardCharsets.UTF_8);
        return value == null ? null : value.toString();
    }

    public void online(long id, Instant now) {
        try {
            Long written = redis.execute(ONLINE, List.of(key(id)),
                    Long.toString(now.plus(properties.presenceTtl()).toEpochMilli()),
                    Long.toString(properties.presenceTtl().toMillis()));
            if (!Long.valueOf(1).equals(written)) throw unavailable();
        } catch (RuntimeException e) { throw unavailable(); }
    }

    public void offline(long id) {
        try { redis.delete(key(id)); }
        catch (RuntimeException e) { throw unavailable(); }
    }

    public void location(long id, LocationRequest location, Instant now) {
        final Long result;
        try {
            result = redis.execute(LOCATION, List.of(key(id)), Double.toString(location.latitude()),
                    Double.toString(location.longitude()), Double.toString(location.accuracyMeters()),
                    Long.toString(location.capturedAt().toEpochMilli()), Long.toString(now.toEpochMilli()),
                    Long.toString(now.plus(properties.presenceTtl()).toEpochMilli()),
                    Long.toString(properties.presenceTtl().toMillis()));
        } catch (RuntimeException e) { throw unavailable(); }
        if (result == null) throw unavailable();
        if (result == 0) throw new ApiException(HttpStatus.CONFLICT, "HELPER_OFFLINE", "Go online before sending a location");
        if (result == -1) throw new ApiException(HttpStatus.CONFLICT, "STALE_LOCATION", "A newer location has already been received");
        if (result != 1) throw unavailable();
    }

    private String key(long id) { return properties.redisKeyPrefix() + "presence:" + id; }
    private static Instant time(Map<Object, Object> values, String key) {
        return Instant.ofEpochMilli(Long.parseLong((String) values.get(key)));
    }
    private static double number(Map<Object, Object> values, String key) {
        double value = Double.parseDouble((String) values.get(key));
        if (!Double.isFinite(value)) throw new IllegalStateException();
        return value;
    }
    private ApiException unavailable() {
        return new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "HELPER_PRESENCE_UNAVAILABLE", "Helper availability is temporarily unavailable");
    }
}
