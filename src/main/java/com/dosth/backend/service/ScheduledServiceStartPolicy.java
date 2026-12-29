package com.dosth.backend.service;

import com.dosth.backend.common.exception.ApiException;
import java.time.Instant;
import org.springframework.http.HttpStatus;

/** Fail-closed start gate for scheduled bookings; acceptance and travel remain separate lifecycle steps. */
public final class ScheduledServiceStartPolicy {
    private ScheduledServiceStartPolicy() {}

    public static void requireAllowed(String bookingType,Instant scheduledAt,Instant now) {
        if("SCHEDULED".equals(bookingType)&&scheduledAt==null)
            throw new ApiException(HttpStatus.CONFLICT,"SCHEDULED_TIME_UNAVAILABLE","The scheduled service time is unavailable");
        if(scheduledAt!=null&&now.isBefore(scheduledAt))
            throw new ApiException(HttpStatus.CONFLICT,"SCHEDULED_SERVICE_NOT_DUE","Service cannot start before its scheduled time");
    }
}
