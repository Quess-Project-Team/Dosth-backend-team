package com.dosth.backend.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import java.math.BigDecimal;
import java.time.Duration;
import org.junit.jupiter.api.Test;

class ScheduledFulfilmentPropertiesTest {
    @Test void defaultKeepsSsfeOffAndCarriesTheApprovedPolicyValues() {
        var policy=ScheduledFulfilmentProperties.defaults();
        assertThat(policy.enabled()).isFalse();assertThat(policy.policyApproved()).isFalse();
        assertThat(policy.minimumAdvanceTime()).isEqualTo(Duration.ofHours(1));
        assertThat(policy.schedulingHorizon()).isEqualTo(Duration.ofDays(7));
        assertThat(policy.readinessLeadTime()).isEqualTo(Duration.ofMinutes(30));
        assertThat(policy.reminderLeadTime()).isEqualTo(Duration.ofMinutes(60));
        assertThat(policy.reconfirmationDeadlineLeadTime()).isEqualTo(Duration.ofMinutes(45));
        assertThat(policy.offerExpiration()).isEqualTo(Duration.ofMinutes(10));
        assertThat(policy.discoveryRetryInterval()).isEqualTo(Duration.ofMinutes(15));
        assertThat(policy.replacementDiscoveryInterval()).isEqualTo(Duration.ofSeconds(60));
        assertThat(policy.capacityHoldTtl()).isEqualTo(Duration.ofMinutes(10));
        assertThat(policy.preServiceBuffer()).isEqualTo(Duration.ofMinutes(30));
        assertThat(policy.capacitySafetyBuffer()).isEqualByComparingTo("0.20");
        assertThat(policy.availabilityWeight()).isEqualByComparingTo("0.40");
        assertThat(policy.ratingWeight()).isEqualByComparingTo("0.30");
        assertThat(policy.acceptanceWeight()).isEqualByComparingTo("0.30");
    }

    @Test void preServiceBufferCanBeIncreasedButCannotBeLowerThanTheMinimum() {
        var custom=new ScheduledFulfilmentProperties(false,false,Duration.ofHours(1),Duration.ofDays(7),
                Duration.ofMinutes(30),Duration.ofMinutes(60),Duration.ofMinutes(45),Duration.ofMinutes(10),
                Duration.ofMinutes(15),Duration.ofSeconds(60),Duration.ofMinutes(10),new BigDecimal("0.20"),
                new BigDecimal("0.40"),new BigDecimal("0.30"),new BigDecimal("0.30"),Duration.ofMinutes(45));
        assertThat(custom.preServiceBuffer()).isEqualTo(Duration.ofMinutes(45));
        assertThatThrownBy(()->new ScheduledFulfilmentProperties(false,false,Duration.ofHours(1),Duration.ofDays(7),
                Duration.ofMinutes(30),Duration.ofMinutes(60),Duration.ofMinutes(45),Duration.ofMinutes(10),
                Duration.ofMinutes(15),Duration.ofSeconds(60),Duration.ofMinutes(10),new BigDecimal("0.20"),
                new BigDecimal("0.40"),new BigDecimal("0.30"),new BigDecimal("0.30"),Duration.ofMinutes(29)))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("Invalid scheduled fulfilment policy");
    }

    @Test void enablingWithoutExplicitPolicyApprovalIsRejected() {
        assertThatThrownBy(()->new ScheduledFulfilmentProperties(true,false,Duration.ofHours(1),Duration.ofDays(7),
                Duration.ofMinutes(30),Duration.ofMinutes(60),Duration.ofMinutes(45),Duration.ofMinutes(10),
                Duration.ofMinutes(15),Duration.ofSeconds(60),Duration.ofMinutes(10),new BigDecimal("0.20"),
                new BigDecimal("0.40"),new BigDecimal("0.30"),new BigDecimal("0.30")))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("explicit policy approval");
    }
}
