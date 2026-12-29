package com.dosth.backend.dynamic;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.dosth.backend.common.exception.ApiException;
import com.dosth.backend.config.ScheduledFulfilmentProperties;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Test;

class ScheduledBookingTimePolicyTest {
    private static final Instant NOW = Instant.parse("2026-12-28T06:30:00Z");
    private final ScheduledBookingTimePolicy policy =
            new ScheduledBookingTimePolicy(enabledDefaults());

    private static ScheduledFulfilmentProperties enabledDefaults() {
        ScheduledFulfilmentProperties defaults = ScheduledFulfilmentProperties.defaults();
        return new ScheduledFulfilmentProperties(true, true, defaults.minimumAdvanceTime(),
                defaults.schedulingHorizon(), defaults.readinessLeadTime(), defaults.reminderLeadTime(),
                defaults.reconfirmationDeadlineLeadTime(), defaults.offerExpiration(),
                defaults.discoveryRetryInterval(), defaults.replacementDiscoveryInterval(),
                defaults.capacityHoldTtl(), defaults.capacitySafetyBuffer(), defaults.availabilityWeight(),
                defaults.ratingWeight(), defaults.acceptanceWeight());
    }

    @Test
    void acceptsExactlyTheMinimumAdvanceTime() {
        assertThatCode(() -> policy.validate(NOW.plusSeconds(3600), NOW)).doesNotThrowAnyException();
    }

    @Test
    void rejectsTimesBelowTheMinimumAdvanceTime() {
        assertThatThrownBy(() -> policy.validate(NOW.plusSeconds(3599), NOW))
                .isInstanceOfSatisfying(ApiException.class,
                        error -> org.assertj.core.api.Assertions.assertThat(error.getCode())
                                .isEqualTo("SCHEDULED_TIME_TOO_SOON"));
    }

    @Test
    void acceptsExactlyTheMaximumSchedulingHorizon() {
        assertThatCode(() -> policy.validate(NOW.plusSeconds(7 * 24 * 3600L), NOW)).doesNotThrowAnyException();
    }

    @Test
    void rejectsTimesBeyondTheMaximumSchedulingHorizon() {
        assertThatThrownBy(() -> policy.validate(NOW.plusSeconds(7 * 24 * 3600L + 1), NOW))
                .isInstanceOfSatisfying(ApiException.class,
                        error -> org.assertj.core.api.Assertions.assertThat(error.getCode())
                                .isEqualTo("SCHEDULED_TIME_TOO_FAR"));
    }

    @Test
    void rejectsPastTimesAndMissingTimestamps() {
        assertThatThrownBy(() -> policy.validate(NOW.minusSeconds(1), NOW))
                .isInstanceOf(ApiException.class);
        assertThatThrownBy(() -> policy.validate(null, NOW))
                .isInstanceOfSatisfying(ApiException.class,
                        error -> org.assertj.core.api.Assertions.assertThat(error.getCode())
                                .isEqualTo("SCHEDULED_TIME_REQUIRED"));
    }

    @Test
    void treatsIstAndUtcRepresentationsAsTheSameInstant() {
        Instant utc = Instant.parse("2026-12-28T08:00:00Z");
        Instant ist = OffsetDateTime.parse("2026-12-28T13:30:00+05:30").toInstant();

        assertThat(ist).isEqualTo(utc);
        assertThatCode(() -> policy.validate(ist, NOW)).doesNotThrowAnyException();
        assertThatCode(() -> policy.validate(OffsetDateTime.ofInstant(utc, ZoneOffset.UTC).toInstant(), NOW))
                .doesNotThrowAnyException();
    }
}
