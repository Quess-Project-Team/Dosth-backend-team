package com.dosth.backend.service;

import com.dosth.backend.config.ScheduledFulfilmentProperties;
import java.time.Instant;

/** Computes feasible lifecycle deadlines for both ordinary and late advance assignments. */
public final class ScheduledLifecycleDeadlines {
    public record DueTimes(Instant reminder,Instant reconfirmationRequest,Instant reconfirmationDeadline,Instant readiness) {}
    private ScheduledLifecycleDeadlines() {}

    public static DueTimes forAssignment(Instant scheduledAt,Instant assignedAt,ScheduledFulfilmentProperties policy) {
        if(scheduledAt==null||assignedAt==null||!scheduledAt.isAfter(assignedAt))
            throw new IllegalArgumentException("A scheduled assignment must be accepted before service start");
        Instant reminder=max(scheduledAt.minus(policy.reminderLeadTime()),assignedAt);
        Instant responseDeadline=max(scheduledAt.minus(policy.reconfirmationDeadlineLeadTime()),
                min(assignedAt.plus(policy.responseWindow()),scheduledAt));
        Instant readiness=max(scheduledAt.minus(policy.readinessLeadTime()),responseDeadline);
        return new DueTimes(reminder,reminder,responseDeadline,readiness);
    }

    private static Instant max(Instant left,Instant right){return left.isAfter(right)?left:right;}
    private static Instant min(Instant left,Instant right){return left.isBefore(right)?left:right;}
}
