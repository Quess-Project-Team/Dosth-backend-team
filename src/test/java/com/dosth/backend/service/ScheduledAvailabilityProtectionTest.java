package com.dosth.backend.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;

import com.dosth.backend.config.HelperWorkflowProperties;
import com.dosth.backend.config.ScheduledFulfilmentProperties;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

class ScheduledAvailabilityProtectionTest {
    @Test void effectiveGapUsesTheGreaterTravelOrConfiguredPreServiceBuffer() {
        assertThat(ScheduledAvailabilityProtection.effectiveGap(Duration.ofMinutes(15), Duration.ofMinutes(30)))
                .isEqualTo(Duration.ofMinutes(30));
        assertThat(ScheduledAvailabilityProtection.effectiveGap(Duration.ofMinutes(60), Duration.ofMinutes(30)))
                .isEqualTo(Duration.ofMinutes(60));
        assertThat(ScheduledAvailabilityProtection.effectiveGap(Duration.ofMinutes(15), Duration.ofMinutes(45)))
                .isEqualTo(Duration.ofMinutes(45));
    }

    @Test void disabledSsfeLeavesExistingAvailabilityUnaffected() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        HelperWorkflowProperties workflows = new HelperWorkflowProperties(false, false, 0, 0, 0, 0,
                Duration.ZERO, Duration.ofMinutes(15), Duration.ZERO, Duration.ZERO, 120, 5, false);
        ScheduledAvailabilityProtection protection = new ScheduledAvailabilityProtection(jdbc, workflows,
                ScheduledFulfilmentProperties.defaults());

        assertThat(protection.available(List.of(12L, 8L), null, Instant.EPOCH, Instant.EPOCH.plusSeconds(60)))
                .containsExactlyInAnyOrder(8L, 12L);
        verifyNoInteractions(jdbc);
    }
}
