package com.dosth.backend.service;

import java.time.Duration;
import java.time.Instant;

/** Deadline-aware replacement cadence; never schedules a discovery after service start. */
public final class ScheduledReplacementPolicy {
    private ScheduledReplacementPolicy() {}

    public static Duration retryInterval(Instant now,Instant scheduledAt,boolean replacement,
            Duration readinessLead,Duration advanceRetry,Duration replacementRetry) {
        boolean catchUp=replacement||!scheduledAt.minus(readinessLead).isAfter(now);
        return catchUp?replacementRetry:advanceRetry;
    }

    public static Instant nextDiscoveryAt(Instant now,Instant scheduledAt,Duration interval) {
        if(!scheduledAt.isAfter(now))return null;
        Instant candidate=now.plus(interval);
        return candidate.isBefore(scheduledAt)?candidate:scheduledAt;
    }
}
