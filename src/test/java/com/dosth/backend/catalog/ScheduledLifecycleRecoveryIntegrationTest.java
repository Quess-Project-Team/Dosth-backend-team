package com.dosth.backend.catalog;

import static org.assertj.core.api.Assertions.assertThat;
import com.dosth.backend.admin.AdminTestSupport;
import com.dosth.backend.dto.HelperWorkflowDtos.Booking;
import com.dosth.backend.service.ScheduledFulfilmentLifecycleService;
import com.dosth.backend.service.ScheduledReadinessService;
import com.dosth.backend.service.ScheduledReconfirmationService;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@TestPropertySource(properties={
        "helper.workflows.enabled=true","helper.workflows.policy-approved=true","helper.workflows.automatic-dispatch=true",
        "helper.workflows.radius-meters=5000","helper.workflows.radius-expansion=2","helper.workflows.batch-size=10",
        "helper.workflows.max-attempts=3","helper.workflows.offer-timeout=60s","helper.workflows.travel-buffer=15m",
        "helper.workflows.scheduled-lead-time=24h","helper.workflows.overtime-timeout=5m",
        "helper.messaging.enabled=true","spring.rabbitmq.listener.simple.auto-startup=false",
        "scheduled-fulfilment.enabled=true","scheduled-fulfilment.policy-approved=true"
})
class ScheduledLifecycleRecoveryIntegrationTest extends CatalogApiTestSupport {
    @Autowired ScheduledFulfilmentLifecycleService lifecycle;
    @Autowired ScheduledReconfirmationService reconfirmation;
    @Autowired ScheduledReadinessService readiness;
    @Autowired PlatformTransactionManager transactionManager;

    @Test void lateAssignmentSchedulesFeasibleDeadlinesAndDurableLifecycleEvents() {
        var ids=fixture(Instant.now().plusSeconds(20*60));Instant now=Instant.now();
        var booking=new Booking(ids.booking(),ids.customer(),ids.helper(),ids.category(),"Recovery","SCHEDULED","ASSIGNED","Recovery",
                20,85,ids.scheduledAt(),BigDecimal.ONE,new BigDecimal("300"),null,null,0,null);
        new TransactionTemplate(transactionManager).executeWithoutResult(tx->lifecycle.assigned(booking,ids.helper(),now));
        var row=db.queryForMap("SELECT reminder_due_at,reconfirmation_due_at,reconfirmation_deadline_at,readiness_due_at FROM scheduled_fulfilment_assignments WHERE booking_id=? AND assignment_generation=0",ids.booking());
        Instant responseDeadline=((java.sql.Timestamp)row.get("reconfirmation_deadline_at")).toInstant();
        Instant readinessDue=((java.sql.Timestamp)row.get("readiness_due_at")).toInstant();
        assertThat(responseDeadline).isAfter(now).isBefore(ids.scheduledAt());
        assertThat(readinessDue).isEqualTo(responseDeadline);
        assertThat(db.queryForList("SELECT event_type FROM outbox WHERE aggregate_id=? AND event_type LIKE 'scheduled.%'",String.class,ids.booking()))
                .contains("scheduled.helper.reminder","scheduled.reconfirmation.requested","scheduled.reconfirmation.deadline","scheduled.readiness.verify");
    }

    @Test void missedReconfirmationRequestsReplacementAndReadinessRecoveryRestoresConsumedWakeups() {
        var missed=fixture(Instant.now().plusSeconds(60*60));Instant now=Instant.now();
        insertAssignment(missed,now.minusSeconds(10*60),"PENDING");
        reconfirmation.expire(missed.booking(),0);
        assertThat(db.queryForObject("SELECT reconfirmation_status FROM scheduled_fulfilment_assignments WHERE booking_id=?",String.class,missed.booking())).isEqualTo("MISSED");
        assertThat(db.queryForObject("SELECT count(*) FROM outbox WHERE aggregate_id=? AND event_type='scheduled.replacement.requested'",Integer.class,missed.booking())).isEqualTo(1);

        var due=fixture(Instant.now().plusSeconds(60*60));
        insertAssignment(due,Instant.now().minusSeconds(1),"PENDING");
        readiness.recoverDue();
        assertThat(db.queryForObject("SELECT count(*) FROM outbox WHERE aggregate_id=? AND event_type='scheduled.readiness.verify' AND helper_consumed_at IS NULL",Integer.class,due.booking())).isEqualTo(1);
    }

    private Fixture fixture(Instant scheduledAt) {
        long customer=AdminTestSupport.createCustomerUser(db,"ACTIVE"),helper=AdminTestSupport.createHelperUser(db,"APPROVED"),category=category(true);
        long booking=db.queryForObject("INSERT INTO bookings(customer_id,helper_id,category_id,booking_type,status,address_text,service_location,scheduled_at,estimated_hours,hourly_rate_snapshot,minimum_hours_snapshot,commission_percent_snapshot,estimate_amount,assigned_at) VALUES (?,?,?,'SCHEDULED','ASSIGNED','Lifecycle recovery',ST_SetSRID(ST_MakePoint(85,20),4326)::geography,?,1,300,1,10,300,now()) RETURNING id",Long.class,customer,helper,category,scheduledAt.atOffset(ZoneOffset.UTC));
        return new Fixture(booking,customer,helper,category,scheduledAt);
    }
    private void insertAssignment(Fixture f,Instant deadline,String reconfirmationStatus) {
        Instant reminder=deadline.minusSeconds(30*60),request=deadline.minusSeconds(15*60),readiness=deadline.plusSeconds(1);
        db.update("INSERT INTO scheduled_fulfilment_assignments(booking_id,assignment_generation,helper_id,scheduled_at,reminder_due_at,reconfirmation_due_at,reconfirmation_deadline_at,readiness_due_at,reconfirmation_status) VALUES (?,0,?,?,?,?,?,?,?)",
                f.booking(),f.helper(),f.scheduledAt().atOffset(ZoneOffset.UTC),reminder.atOffset(ZoneOffset.UTC),request.atOffset(ZoneOffset.UTC),deadline.atOffset(ZoneOffset.UTC),readiness.atOffset(ZoneOffset.UTC),reconfirmationStatus);
    }
    private record Fixture(long booking,long customer,long helper,long category,Instant scheduledAt) {}
}
