package com.dosth.backend.service;

import java.time.Instant;

/** Pure, explicit readiness rules shared by the live verifier and focused unit tests. */
public final class ScheduledReadinessDecision {
    public record Decision(String status, String assessment, boolean replacementRequired) {}

    private ScheduledReadinessDecision() {}

    public static Decision assess(boolean reconfirmed, boolean eligible, boolean online, boolean fresh,
            double distanceMeters, double maximumDistanceMeters, Double routeEtaSeconds,
            Instant now, Instant scheduledAt) {
        if (!reconfirmed) return unavailable("RECONFIRMATION_NOT_CONFIRMED");
        if (!eligible) return unavailable("HELPER_INELIGIBLE");
        if (!online) return unavailable("HELPER_OFFLINE");
        if (!fresh) return unavailable("LOCATION_STALE");
        if (!Double.isFinite(distanceMeters) || distanceMeters < 0
                || !Double.isFinite(maximumDistanceMeters) || maximumDistanceMeters <= 0)
            return unavailable("PROXIMITY_UNAVAILABLE");
        if (!scheduledAt.isAfter(now)) return unavailable("SERVICE_START_REACHED");
        if (distanceMeters > maximumDistanceMeters) return unavailable("OUTSIDE_PROXIMITY");
        if (routeEtaSeconds == null) return new Decision("READY", "PROXIMITY_ONLY", false);
        if (!Double.isFinite(routeEtaSeconds) || routeEtaSeconds < 0)
            return new Decision("READY", "PROXIMITY_ONLY", false);
        double remainingSeconds = (double) (scheduledAt.toEpochMilli() - now.toEpochMilli()) / 1000.0;
        if (routeEtaSeconds > remainingSeconds) return unavailable("ROUTE_ETA_AFTER_START");
        return new Decision("READY", "ROAD_ETA", false);
    }

    private static Decision unavailable(String assessment) {
        return new Decision("UNAVAILABLE", assessment, true);
    }
}
