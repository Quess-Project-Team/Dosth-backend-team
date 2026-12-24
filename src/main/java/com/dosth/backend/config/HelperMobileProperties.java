package com.dosth.backend.config;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.ConstructorBinding;
import org.springframework.boot.context.properties.bind.DefaultValue;

/** Operational freshness settings, not booking or scheduling policy. */
@ConfigurationProperties("helper.mobile")
public record HelperMobileProperties(
        @DefaultValue("120s") Duration presenceTtl,
        @DefaultValue("120s") Duration locationMaxAge,
        @DefaultValue("30s") Duration locationSnapshotInterval,
        @DefaultValue("dosth:helper-mobile:") String redisKeyPrefix,
        @DefaultValue("60s") Duration locationFutureSkew) {
    public HelperMobileProperties(Duration presenceTtl, Duration locationMaxAge,
            Duration locationSnapshotInterval, String redisKeyPrefix) {
        this(presenceTtl, locationMaxAge, locationSnapshotInterval, redisKeyPrefix, Duration.ofSeconds(60));
    }

    @ConstructorBinding
    public HelperMobileProperties {
        requireRange(presenceTtl, Duration.ofSeconds(10), Duration.ofMinutes(10), "presence TTL");
        requireRange(locationMaxAge, Duration.ofSeconds(5), Duration.ofMinutes(5), "location maximum age");
        requireRange(locationSnapshotInterval, Duration.ofSeconds(1), locationMaxAge, "snapshot interval");
        requireRange(locationFutureSkew, Duration.ZERO, Duration.ofMinutes(5), "location future skew");
        if (redisKeyPrefix == null || !redisKeyPrefix.startsWith("dosth:helper-mobile:")
                || !redisKeyPrefix.matches("[A-Za-z0-9:_-]{20,120}")) {
            throw new IllegalArgumentException("Helper Redis keys must use the dedicated helper-mobile namespace");
        }
    }

    private static void requireRange(Duration value, Duration min, Duration max, String name) {
        if (value == null || value.compareTo(min) < 0 || value.compareTo(max) > 0) {
            throw new IllegalArgumentException("Invalid Helper " + name);
        }
    }
}
