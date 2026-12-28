package com.dosth.backend.dynamic;

import com.dosth.backend.common.exception.ApiException;
import com.dosth.backend.config.ScheduledFulfilmentProperties;
import java.time.DateTimeException;
import java.time.Instant;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

@Component
public final class ScheduledBookingTimePolicy {
    private final ScheduledFulfilmentProperties policy;

    public ScheduledBookingTimePolicy(ScheduledFulfilmentProperties policy) {
        this.policy = policy;
    }

    public boolean enabled() {
        return policy.enabled();
    }

    public java.time.Duration schedulingHorizon() {
        return policy.schedulingHorizon();
    }

    public void validate(Instant scheduledAt, Instant now) {
        if (scheduledAt == null) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "SCHEDULED_TIME_REQUIRED",
                    "scheduledAt is required for a scheduled booking");
        }
        final Instant earliest;
        final Instant latest;
        try {
            earliest = now.plus(policy.minimumAdvanceTime());
            latest = now.plus(policy.schedulingHorizon());
        } catch (DateTimeException | ArithmeticException error) {
            throw new IllegalStateException("Scheduled fulfilment time policy is outside the supported range", error);
        }
        if (scheduledAt.isBefore(earliest)) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "SCHEDULED_TIME_TOO_SOON",
                    "Scheduled service must be at least " + policy.minimumAdvanceTime() + " in the future");
        }
        if (scheduledAt.isAfter(latest)) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "SCHEDULED_TIME_TOO_FAR",
                    "Scheduled service cannot be more than " + policy.schedulingHorizon() + " in the future");
        }
    }
}
