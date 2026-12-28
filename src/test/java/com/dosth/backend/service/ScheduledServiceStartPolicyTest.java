package com.dosth.backend.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import com.dosth.backend.common.exception.ApiException;
import java.time.Instant;
import org.junit.jupiter.api.Test;

class ScheduledServiceStartPolicyTest {
    private final Instant start=Instant.parse("2027-01-10T12:00:00Z");

    @Test void scheduledStartIsRejectedUntilTheExactScheduledInstant() {
        assertThatThrownBy(()->ScheduledServiceStartPolicy.requireAllowed("SCHEDULED",start,start.minusSeconds(1)))
                .isInstanceOfSatisfying(ApiException.class,e->assertThat(e.getCode()).isEqualTo("SCHEDULED_SERVICE_NOT_DUE"));
        assertThatCode(()->ScheduledServiceStartPolicy.requireAllowed("SCHEDULED",start,start)).doesNotThrowAnyException();
        assertThatCode(()->ScheduledServiceStartPolicy.requireAllowed("SCHEDULED",start,start.plusSeconds(1))).doesNotThrowAnyException();
    }

    @Test void missingScheduledTimeFailsClosedAndInstantBookingsRemainUnaffected() {
        assertThatThrownBy(()->ScheduledServiceStartPolicy.requireAllowed("SCHEDULED",null,start))
                .isInstanceOfSatisfying(ApiException.class,e->assertThat(e.getCode()).isEqualTo("SCHEDULED_TIME_UNAVAILABLE"));
        assertThatCode(()->ScheduledServiceStartPolicy.requireAllowed("INSTANT",null,start)).doesNotThrowAnyException();
    }
}
