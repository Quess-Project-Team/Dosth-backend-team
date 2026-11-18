package com.dosth.backend.config;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/** No production dispatch/scheduling defaults: enabling requires an explicit reviewed policy. */
@ConfigurationProperties("helper.workflows")
public record HelperWorkflowProperties(@DefaultValue("false") boolean enabled,
        @DefaultValue("false") boolean policyApproved,
        @DefaultValue("0") double radiusMeters,@DefaultValue("0") int batchSize,
        @DefaultValue("0") int maxAttempts,@DefaultValue("0") double radiusExpansion,
        @DefaultValue("0s") Duration offerTimeout,@DefaultValue("0s") Duration travelBuffer,
        @DefaultValue("0s") Duration scheduledLeadTime,@DefaultValue("0s") Duration overtimeTimeout,
        @DefaultValue("120") int maxOvertimeMinutes,@DefaultValue("5") int otpMaxAttempts,
        @DefaultValue("false") boolean automaticDispatch) {
    public HelperWorkflowProperties {
        if(enabled&&(!policyApproved||!Double.isFinite(radiusMeters)||radiusMeters<=0||radiusMeters>100_000||batchSize<1||batchSize>100
                ||maxAttempts<1||maxAttempts>10||!Double.isFinite(radiusExpansion)||radiusExpansion<1||radiusExpansion>5
                ||offerTimeout.isZero()||offerTimeout.isNegative()||offerTimeout.compareTo(Duration.ofMinutes(5))>0
                ||travelBuffer.isNegative()||scheduledLeadTime.isNegative()||overtimeTimeout.isZero()||overtimeTimeout.isNegative()
                ||maxOvertimeMinutes<30||maxOvertimeMinutes%30!=0||otpMaxAttempts<1||otpMaxAttempts>10)) {
            throw new IllegalArgumentException("Helper workflows require an explicit approved dispatch/scheduling policy");
        }
    }
}
