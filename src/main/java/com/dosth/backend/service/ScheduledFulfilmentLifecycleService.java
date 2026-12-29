package com.dosth.backend.service;

import com.dosth.backend.config.ScheduledFulfilmentProperties;
import com.dosth.backend.dto.HelperWorkflowDtos.Booking;
import java.time.Instant;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import static com.dosth.backend.repository.HelperBookingRepository.at;

/** Persists one generation-scoped scheduled lifecycle and its first due notifications atomically. */
@Service
@ConditionalOnProperty(name="scheduled-fulfilment.enabled",havingValue="true")
public class ScheduledFulfilmentLifecycleService {
    private final JdbcTemplate jdbc;
    private final HelperWorkflowEvents events;
    private final ScheduledFulfilmentProperties policy;
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    private ScheduledFulfilmentMetrics metrics;

    public ScheduledFulfilmentLifecycleService(JdbcTemplate jdbc,HelperWorkflowEvents events,
            ScheduledFulfilmentProperties policy) {
        this.jdbc=jdbc; this.events=events; this.policy=policy;
    }

    @Transactional(propagation=Propagation.MANDATORY)
    public void assigned(Booking booking,long helperId,Instant now) {
        if (booking.scheduledAt()==null) return;
        var due=ScheduledLifecycleDeadlines.forAssignment(booking.scheduledAt(),now,policy);
        int inserted=jdbc.update("""
                INSERT INTO scheduled_fulfilment_assignments(booking_id,assignment_generation,helper_id,scheduled_at,
                    reminder_due_at,reconfirmation_due_at,reconfirmation_deadline_at,readiness_due_at)
                VALUES (?,?,?,?,?,?,?,?) ON CONFLICT(booking_id,assignment_generation) DO NOTHING
                """,booking.id(),booking.assignmentGeneration(),helperId,at(booking.scheduledAt()),at(due.reminder()),
                at(due.reconfirmationRequest()),at(due.reconfirmationDeadline()),at(due.readiness()));
        if (inserted!=1) return;
        if(metrics!=null)metrics.record(ScheduledFulfilmentMetrics.Stage.ASSIGNMENT,ScheduledFulfilmentMetrics.Outcome.COMMITTED);
        events.emit(booking.id(),helperId,"scheduled.helper.reminder",due.reminder(),booking.assignmentGeneration());
        events.emit(booking.id(),helperId,"scheduled.reconfirmation.requested",due.reconfirmationRequest(),booking.assignmentGeneration());
        events.emit(booking.id(),null,"scheduled.reconfirmation.deadline",due.reconfirmationDeadline(),booking.assignmentGeneration());
        events.emit(booking.id(),null,"scheduled.readiness.verify",due.readiness(),booking.assignmentGeneration());
    }
}
