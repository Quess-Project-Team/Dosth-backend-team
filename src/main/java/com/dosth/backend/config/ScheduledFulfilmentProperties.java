package com.dosth.backend.config;

import java.math.BigDecimal;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/** Approved scheduling policy settings. SSFE remains inactive until explicitly enabled. */
@ConfigurationProperties("scheduled-fulfilment")
public record ScheduledFulfilmentProperties(
        @DefaultValue("false") boolean enabled,
        @DefaultValue("false") boolean policyApproved,
        @DefaultValue("PT1H") Duration minimumAdvanceTime,
        @DefaultValue("P7D") Duration schedulingHorizon,
        @DefaultValue("PT30M") Duration readinessLeadTime,
        @DefaultValue("PT60M") Duration reminderLeadTime,
        @DefaultValue("PT45M") Duration reconfirmationDeadlineLeadTime,
        @DefaultValue("PT10M") Duration offerExpiration,
        @DefaultValue("PT15M") Duration discoveryRetryInterval,
        @DefaultValue("PT60S") Duration replacementDiscoveryInterval,
        @DefaultValue("PT10M") Duration capacityHoldTtl,
        @DefaultValue("0.20") BigDecimal capacitySafetyBuffer,
        @DefaultValue("0.40") BigDecimal availabilityWeight,
        @DefaultValue("0.30") BigDecimal ratingWeight,
        @DefaultValue("0.30") BigDecimal acceptanceWeight,
        @DefaultValue("PT30M") Duration preServiceBuffer) {

    /** Compatibility constructor for existing policy fixtures and callers. */
    public ScheduledFulfilmentProperties(boolean enabled, boolean policyApproved,
            Duration minimumAdvanceTime, Duration schedulingHorizon, Duration readinessLeadTime,
            Duration reminderLeadTime, Duration reconfirmationDeadlineLeadTime, Duration offerExpiration,
            Duration discoveryRetryInterval, Duration replacementDiscoveryInterval, Duration capacityHoldTtl,
            BigDecimal capacitySafetyBuffer, BigDecimal availabilityWeight, BigDecimal ratingWeight,
            BigDecimal acceptanceWeight) {
        this(enabled, policyApproved, minimumAdvanceTime, schedulingHorizon, readinessLeadTime,
                reminderLeadTime, reconfirmationDeadlineLeadTime, offerExpiration, discoveryRetryInterval,
                replacementDiscoveryInterval, capacityHoldTtl, capacitySafetyBuffer, availabilityWeight,
                ratingWeight, acceptanceWeight, Duration.ofMinutes(30));
    }

    public static ScheduledFulfilmentProperties defaults() {
        return new ScheduledFulfilmentProperties(false, false, Duration.ofHours(1), Duration.ofDays(7),
                Duration.ofMinutes(30), Duration.ofMinutes(60), Duration.ofMinutes(45),
                Duration.ofMinutes(10), Duration.ofMinutes(15), Duration.ofSeconds(60), Duration.ofMinutes(10),
                new BigDecimal("0.20"), new BigDecimal("0.40"), new BigDecimal("0.30"), new BigDecimal("0.30"),
                Duration.ofMinutes(30));
    }

    @org.springframework.boot.context.properties.bind.ConstructorBinding
    public ScheduledFulfilmentProperties {
        if (minimumAdvanceTime == null || minimumAdvanceTime.isNegative() || minimumAdvanceTime.isZero()
                || schedulingHorizon == null || schedulingHorizon.compareTo(minimumAdvanceTime) <= 0
                || readinessLeadTime == null || readinessLeadTime.isNegative() || readinessLeadTime.isZero()
                || reminderLeadTime == null || reminderLeadTime.compareTo(readinessLeadTime) <= 0
                || reconfirmationDeadlineLeadTime == null
                || reconfirmationDeadlineLeadTime.compareTo(readinessLeadTime) <= 0
                || reconfirmationDeadlineLeadTime.compareTo(reminderLeadTime) >= 0
                || offerExpiration == null || offerExpiration.isNegative() || offerExpiration.isZero()
                || discoveryRetryInterval == null || discoveryRetryInterval.isNegative()
                || discoveryRetryInterval.isZero()
                || replacementDiscoveryInterval == null || replacementDiscoveryInterval.isNegative()
                || replacementDiscoveryInterval.isZero()
                || capacityHoldTtl == null || capacityHoldTtl.isNegative() || capacityHoldTtl.isZero()
                || preServiceBuffer == null || preServiceBuffer.compareTo(Duration.ofMinutes(30)) < 0
                || capacitySafetyBuffer == null || capacitySafetyBuffer.signum() < 0
                || capacitySafetyBuffer.compareTo(BigDecimal.ONE) > 0
                || availabilityWeight == null || ratingWeight == null || acceptanceWeight == null
                || availabilityWeight.signum() < 0 || ratingWeight.signum() < 0 || acceptanceWeight.signum() < 0
                || availabilityWeight.add(ratingWeight).add(acceptanceWeight).compareTo(BigDecimal.ONE) != 0) {
            throw new IllegalArgumentException("Invalid scheduled fulfilment policy configuration");
        }
        if (enabled && !policyApproved) {
            throw new IllegalArgumentException("Scheduled fulfilment requires explicit policy approval");
        }
    }

    public Duration responseWindow() {
        return reminderLeadTime.minus(reconfirmationDeadlineLeadTime);
    }

    public Duration renewalInterval() {
        return capacityHoldTtl.dividedBy(2);
    }
}
