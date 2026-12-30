package com.dosth.backend.catalog;

import static org.assertj.core.api.Assertions.assertThat;
import com.dosth.backend.admin.AdminTestSupport;
import com.dosth.backend.dto.HelperWorkflowDtos.Booking;
import com.dosth.backend.dto.CustomerMobileDtos.BookingCancellationRequest;
import com.dosth.backend.service.CustomerBookingService;
import com.dosth.backend.service.HelperEligibilityService;
import com.dosth.backend.service.HelperMobilePresenceStore;
import com.dosth.backend.service.ScheduledAdvanceDiscoveryService;
import com.dosth.backend.service.ScheduledFulfilmentLifecycleService;
import com.dosth.backend.service.ScheduledReplacementService;
import com.dosth.backend.service.ScheduledReadinessService;
import com.dosth.backend.service.ScheduledReconfirmationService;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;

@TestPropertySource(properties={
        "helper.workflows.enabled=true","helper.workflows.policy-approved=true","helper.workflows.automatic-dispatch=true",
        "helper.workflows.radius-meters=5000","helper.workflows.radius-expansion=2","helper.workflows.batch-size=10",
        "helper.workflows.max-attempts=3","helper.workflows.offer-timeout=60s","helper.workflows.travel-buffer=15m",
        "helper.workflows.scheduled-lead-time=24h","helper.workflows.overtime-timeout=5m",
        "helper.messaging.enabled=true","spring.rabbitmq.listener.simple.auto-startup=false",
        "scheduled-fulfilment.enabled=true","scheduled-fulfilment.policy-approved=true"
})
@EnabledIfEnvironmentVariable(named="DOSTH_HELPER_MOBILE_TEST_URL",matches="jdbc:postgresql://127\\.0\\.0\\.1:[0-9]+/dosth_helper_mobile_test_[a-z0-9_]+")
class ScheduledLifecycleRecoveryIntegrationTest extends CatalogApiTestSupport {
    @Autowired ScheduledFulfilmentLifecycleService lifecycle;
    @Autowired ScheduledReconfirmationService reconfirmation;
    @Autowired ScheduledReadinessService readiness;
    @Autowired ScheduledAdvanceDiscoveryService advance;
    @Autowired ScheduledReplacementService replacement;
    @Autowired CustomerBookingService customerBookings;
    @Autowired PlatformTransactionManager transactionManager;
    @MockitoBean HelperEligibilityService eligibility;
    @MockitoBean HelperMobilePresenceStore presence;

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

    @Test void dueLiveReadinessUsesCurrentPresenceAndRequestsReplacementForUnavailableHelper() {
        var f=fixture(Instant.now().plusSeconds(15*60));
        db.update("INSERT INTO helper_categories(helper_id,category_id) VALUES (?,?)",f.helper(),f.category());
        db.update("INSERT INTO helper_service_areas(helper_id,center,radius_meters,valid_from) VALUES (?,ST_SetSRID(ST_MakePoint(85,20),4326)::geography,5000,now()-interval '1 day')",f.helper());
        when(eligibility.check(f.helper())).thenReturn(new HelperEligibilityService.Eligibility(true,java.util.List.of()));
        when(presence.read(eq(f.helper()),any(Instant.class))).thenReturn(new HelperMobilePresenceStore.Presence(false,null,null));
        insertAssignment(f,Instant.now().minusSeconds(2),"CONFIRMED");

        readiness.verify(f.booking(),0);

        assertThat(db.queryForObject("SELECT readiness_status FROM scheduled_fulfilment_assignments WHERE booking_id=?",String.class,f.booking())).isEqualTo("UNAVAILABLE");
        assertThat(db.queryForObject("SELECT count(*) FROM outbox WHERE aggregate_id=? AND event_type='scheduled.replacement.requested'",Integer.class,f.booking())).isEqualTo(1);
    }

    @Test void automaticReplacementReleasesOldReservationAndReacquiresCapacity() {
        var f=fixture(Instant.now().plusSeconds(2*60*60));
        insertAssignment(f,f.scheduledAt().minusSeconds(45*60),"CONFIRMED");
        Instant occupiedEnd=f.scheduledAt().plusSeconds(75*60),expiresAt=Instant.now().plusSeconds(10*60);
        db.update("INSERT INTO helper_booking_reservations(booking_id,helper_id,occupied_start,occupied_end,assignment_generation) VALUES (?,?,?,?,0)",
                f.booking(),f.helper(),f.scheduledAt().atOffset(ZoneOffset.UTC),occupiedEnd.atOffset(ZoneOffset.UTC));
        db.update("""
                INSERT INTO scheduled_capacity_holds(booking_id,category_id,service_location,occupied_start,occupied_end,status,expires_at)
                SELECT id,category_id,service_location,scheduled_at,?,'CONVERTED',? FROM bookings WHERE id=?
                """,occupiedEnd.atOffset(ZoneOffset.UTC),expiresAt.atOffset(ZoneOffset.UTC),f.booking());

        Instant before=Instant.now();
        ScheduledReplacementService.Result result=new TransactionTemplate(transactionManager).execute(tx->
                replacement.replaceCurrent(f.booking(),0,"helper unavailable",null));

        assertThat(result).isNotNull();assertThat(result.status()).isEqualTo("SEARCHING");assertThat(result.assignmentGeneration()).isEqualTo(1);
        assertThat(result.nextDiscoveryAt()).isAfter(before).isBefore(before.plusSeconds(61));
        assertThat(db.queryForMap("SELECT status::text,assignment_generation,helper_id FROM bookings WHERE id=?",f.booking()))
                .containsEntry("status","SEARCHING").containsEntry("assignment_generation",1).containsEntry("helper_id",null);
        assertThat(db.queryForObject("SELECT released_at IS NOT NULL FROM helper_booking_reservations WHERE booking_id=?",Boolean.class,f.booking())).isTrue();
        assertThat(db.queryForObject("SELECT status FROM scheduled_capacity_holds WHERE booking_id=?",String.class,f.booking())).isEqualTo("ACTIVE");
        assertThat(db.queryForObject("SELECT count(*) FROM outbox WHERE aggregate_id=? AND event_type='dispatch.work' AND (payload->>'assignment_generation')::integer=1",Integer.class,f.booking())).isEqualTo(1);
    }

    @Test void customerCancellationReleasesScheduledCapacityAndTerminalDeadlineClosesUnassignedWork() {
        long customer=AdminTestSupport.createCustomerUser(db,"ACTIVE"),category=category(true);
        Instant future=Instant.now().plusSeconds(2*60*60);
        long cancelled=searchingBooking(customer,category,future);
        insertCapacityHold(cancelled,future,"ACTIVE",Instant.now().plusSeconds(10*60));

        customerBookings.cancelBooking(customer,cancelled,new BookingCancellationRequest("Customer cancelled"));
        assertThat(db.queryForObject("SELECT status FROM scheduled_capacity_holds WHERE booking_id=?",String.class,cancelled)).isEqualTo("RELEASED");

        long overdue=searchingBooking(customer,category,Instant.now().minusSeconds(60));
        insertCapacityHold(overdue,Instant.now().minusSeconds(60),"ACTIVE",Instant.now().plusSeconds(10*60));
        advance.discover(overdue);
        assertThat(db.queryForObject("SELECT status::text FROM bookings WHERE id=?",String.class,overdue)).isEqualTo("NO_HELPER");
        assertThat(db.queryForObject("SELECT status FROM scheduled_capacity_holds WHERE booking_id=?",String.class,overdue)).isEqualTo("RELEASED");
    }

    private Fixture fixture(Instant scheduledAt) {
        long customer=AdminTestSupport.createCustomerUser(db,"ACTIVE"),helper=AdminTestSupport.createHelperUser(db,"APPROVED"),category=category(true);
        long booking=db.queryForObject("INSERT INTO bookings(customer_id,helper_id,category_id,booking_type,status,address_text,service_location,scheduled_at,estimated_hours,hourly_rate_snapshot,minimum_hours_snapshot,commission_percent_snapshot,estimate_amount,assigned_at) VALUES (?,?,?,'SCHEDULED','ASSIGNED','Lifecycle recovery',ST_SetSRID(ST_MakePoint(85,20),4326)::geography,?,1,300,1,10,300,now()) RETURNING id",Long.class,customer,helper,category,scheduledAt.atOffset(ZoneOffset.UTC));
        return new Fixture(booking,customer,helper,category,scheduledAt);
    }
    private long searchingBooking(long customer,long category,Instant scheduledAt) {
        return db.queryForObject("""
                INSERT INTO bookings(customer_id,category_id,booking_type,status,address_text,service_location,scheduled_at,
                    estimated_hours,hourly_rate_snapshot,minimum_hours_snapshot,commission_percent_snapshot,estimate_amount)
                VALUES (?,?,'SCHEDULED','SEARCHING','Recovery',ST_SetSRID(ST_MakePoint(85,20),4326)::geography,?,1,300,1,10,300)
                RETURNING id
                """,Long.class,customer,category,scheduledAt.atOffset(ZoneOffset.UTC));
    }
    private void insertCapacityHold(long booking,Instant scheduledAt,String state,Instant expiry) {
        db.update("""
                INSERT INTO scheduled_capacity_holds(booking_id,category_id,service_location,occupied_start,occupied_end,status,expires_at)
                SELECT id,category_id,service_location,scheduled_at,scheduled_at+interval '75 minutes',?,? FROM bookings WHERE id=?
                """,state,expiry.atOffset(ZoneOffset.UTC),booking);
    }
    private void insertAssignment(Fixture f,Instant deadline,String reconfirmationStatus) {
        Instant reminder=deadline.minusSeconds(30*60),request=deadline.minusSeconds(15*60),readiness=deadline.plusSeconds(1);
        db.update("INSERT INTO scheduled_fulfilment_assignments(booking_id,assignment_generation,helper_id,scheduled_at,reminder_due_at,reconfirmation_due_at,reconfirmation_deadline_at,readiness_due_at,reconfirmation_status) VALUES (?,0,?,?,?,?,?,?,?)",
                f.booking(),f.helper(),f.scheduledAt().atOffset(ZoneOffset.UTC),reminder.atOffset(ZoneOffset.UTC),request.atOffset(ZoneOffset.UTC),deadline.atOffset(ZoneOffset.UTC),readiness.atOffset(ZoneOffset.UTC),reconfirmationStatus);
    }
    private record Fixture(long booking,long customer,long helper,long category,Instant scheduledAt) {}
}
