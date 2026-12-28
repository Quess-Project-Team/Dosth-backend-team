package com.dosth.backend.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import java.time.Instant;
import org.junit.jupiter.api.Test;

class ScheduledLifecycleDeadlinesTest {
    private final com.dosth.backend.config.ScheduledFulfilmentProperties policy=
            com.dosth.backend.config.ScheduledFulfilmentProperties.defaults();
    private final Instant service=Instant.parse("2027-01-10T12:00:00Z");

    @Test void usesApprovedReminderDeadlineAndReadinessWhenAssignmentIsEarly() {
        var due=ScheduledLifecycleDeadlines.forAssignment(service,service.minusSeconds(4200),policy);
        assertThat(due.reminder()).isEqualTo(service.minusSeconds(3600));
        assertThat(due.reconfirmationDeadline()).isEqualTo(service.minusSeconds(2700));
        assertThat(due.readiness()).isEqualTo(service.minusSeconds(1800));
    }

    @Test void lateAssignmentGetsResponseTimeBeforeReadinessAndCannotSchedulePastDueWork() {
        Instant assigned=service.minusSeconds(1200);
        var due=ScheduledLifecycleDeadlines.forAssignment(service,assigned,policy);
        assertThat(due.reminder()).isEqualTo(assigned);
        assertThat(due.reconfirmationDeadline()).isEqualTo(assigned.plusSeconds(900));
        assertThat(due.readiness()).isEqualTo(due.reconfirmationDeadline());
        assertThat(due.reconfirmationDeadline()).isAfter(assigned).isBefore(service);
    }

    @Test void assignmentNearStartIsBoundedByServiceDeadline() {
        Instant assigned=service.minusSeconds(120);
        var due=ScheduledLifecycleDeadlines.forAssignment(service,assigned,policy);
        assertThat(due.reconfirmationDeadline()).isEqualTo(service);
        assertThat(due.readiness()).isEqualTo(service);
    }

    @Test void rejectsAssignmentAfterServiceStart() {
        assertThatThrownBy(()->ScheduledLifecycleDeadlines.forAssignment(service,service,policy))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
