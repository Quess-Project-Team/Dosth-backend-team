package com.dosth.backend.service;

import com.dosth.backend.config.HelperMobileProperties;
import com.dosth.backend.dto.HelperMobileDtos.Location;
import java.time.Duration;
import java.time.Instant;

/**
 * Shared helper GPS timestamp acceptance and freshness policy.
 *
 * <p>A captured timestamp is acceptable up to {@code futureSkew} ahead of the server clock, and its
 * effective capture time is clamped to {@code now} so future-dated clocks never extend freshness.
 */
public final class HelperLocationFreshness {
    public static final Duration DEFAULT_MAX_AGE = Duration.ofSeconds(120);
    public static final Duration DEFAULT_FUTURE_SKEW = Duration.ofSeconds(60);

    private HelperLocationFreshness() {
    }

    public static boolean isAcceptable(Instant capturedAt, Instant now, Duration futureSkew) {
        if (capturedAt == null || now == null || futureSkew == null || futureSkew.isNegative()) {
            return false;
        }
        return !capturedAt.isAfter(now.plus(futureSkew));
    }

    public static Instant effectiveCapturedAt(Instant capturedAt, Instant now) {
        if (capturedAt == null) {
            return null;
        }
        if (now == null) {
            return capturedAt;
        }
        return capturedAt.isAfter(now) ? now : capturedAt;
    }

    public static Instant freshUntil(Instant capturedAt, Instant now, Duration maxAge) {
        if (capturedAt == null || now == null || maxAge == null) {
            return null;
        }
        return effectiveCapturedAt(capturedAt, now).plus(maxAge);
    }

    public static boolean isFresh(Instant capturedAt, Instant now, Duration maxAge, Duration futureSkew) {
        if (!isAcceptable(capturedAt, now, futureSkew) || maxAge == null || maxAge.isNegative()) {
            return false;
        }
        return freshUntil(capturedAt, now, maxAge).isAfter(now);
    }

    public static boolean isFresh(Instant capturedAt, Instant now, HelperMobileProperties properties) {
        Duration maxAge = properties == null ? DEFAULT_MAX_AGE : properties.locationMaxAge();
        Duration futureSkew = properties == null ? DEFAULT_FUTURE_SKEW : properties.locationFutureSkew();
        return isFresh(capturedAt, now, maxAge, futureSkew);
    }

    public static boolean isFresh(Location location, Instant now, HelperMobileProperties properties) {
        Duration maxAge = properties == null ? DEFAULT_MAX_AGE : properties.locationMaxAge();
        Duration futureSkew = properties == null ? DEFAULT_FUTURE_SKEW : properties.locationFutureSkew();
        return isFresh(location, now, maxAge, futureSkew);
    }

    public static boolean isFresh(Location location, Instant now, Duration maxAge, Duration futureSkew) {
        if (location == null || location.freshUntil() == null || now == null) {
            return false;
        }
        return location.freshUntil().isAfter(now)
                && isFresh(location.capturedAt(), now, maxAge, futureSkew);
    }
}
