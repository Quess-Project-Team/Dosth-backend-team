package com.dosth.backend.service;

import static org.assertj.core.api.Assertions.assertThat;
import java.time.Duration;
import java.time.Instant;
import org.junit.jupiter.api.Test;

class ScheduledReplacementPolicyTest {
    private final Instant start=Instant.parse("2027-01-10T12:00:00Z");

    @Test void ordinaryAdvanceSearchUsesTheLongerApprovedRetryUntilCatchUpWindow() {
        var regular=Duration.ofMinutes(15);var replacement=Duration.ofSeconds(60);var lead=Duration.ofMinutes(30);
        assertThat(ScheduledReplacementPolicy.retryInterval(start.minusSeconds(1860),start,false,lead,regular,replacement))
                .isEqualTo(regular);
        assertThat(ScheduledReplacementPolicy.retryInterval(start.minusSeconds(1800),start,false,lead,regular,replacement))
                .isEqualTo(replacement);
        assertThat(ScheduledReplacementPolicy.retryInterval(start.minusSeconds(7200),start,true,lead,regular,replacement))
                .isEqualTo(replacement);
    }

    @Test void retryDeadlineIsCappedAtServiceStartAndNoRetryIsScheduledAfterStart() {
        assertThat(ScheduledReplacementPolicy.nextDiscoveryAt(start.minusSeconds(20),start,Duration.ofSeconds(60)))
                .isEqualTo(start);
        assertThat(ScheduledReplacementPolicy.nextDiscoveryAt(start,start,Duration.ofSeconds(60))).isNull();
    }
}
