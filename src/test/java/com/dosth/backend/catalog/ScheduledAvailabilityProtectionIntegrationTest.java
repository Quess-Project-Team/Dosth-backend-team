package com.dosth.backend.catalog;

import static org.assertj.core.api.Assertions.assertThat;
import com.dosth.backend.admin.AdminTestSupport;
import com.dosth.backend.dto.HelperWorkflowDtos.Booking;
import com.dosth.backend.repository.HelperBookingRepository;
import com.dosth.backend.service.HelperSchedulingService;
import com.dosth.backend.service.HelperEligibilityService;
import com.dosth.backend.service.ScheduledCapacityEstimator;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.Mockito.when;

@TestPropertySource(properties={
        "helper.workflows.enabled=true","helper.workflows.policy-approved=true","helper.workflows.automatic-dispatch=true",
        "helper.workflows.radius-meters=5000","helper.workflows.radius-expansion=2","helper.workflows.batch-size=10",
        "helper.workflows.max-attempts=3","helper.workflows.offer-timeout=60s","helper.workflows.travel-buffer=15m",
        "helper.workflows.scheduled-lead-time=24h","helper.workflows.overtime-timeout=5m",
        "helper.messaging.enabled=true","spring.rabbitmq.listener.simple.auto-startup=false",
        "scheduled-fulfilment.enabled=true","scheduled-fulfilment.policy-approved=true",
        "scheduled-fulfilment.pre-service-buffer=PT30M"
})
class ScheduledAvailabilityProtectionIntegrationTest extends CatalogApiTestSupport {
    @Autowired HelperSchedulingService scheduling;
    @Autowired HelperBookingRepository bookings;
    @Autowired ScheduledCapacityEstimator capacity;
    @MockitoBean HelperEligibilityService eligibility;

    @Test void scalarAndBulkEligibilityProtectOnlyTheFinalThirtyMinutes() {
        long customer=AdminTestSupport.createCustomerUser(db,"ACTIVE");
        long category=category(true);
        long exactHelper=helper(category);
        long conflictingHelper=helper(category);
        long twentyNineMinuteHelper=helper(category);
        long uncommittedHelper=helper(category);
        Instant now=Instant.now().truncatedTo(ChronoUnit.MICROS);
        Instant exactStart=now.plusSeconds(2*60*60);
        Instant conflictingStart=exactStart.minusSeconds(1);
        Instant twentyNineMinuteStart=exactStart.minusSeconds(60);
        acceptedScheduledBooking(customer,category,exactHelper,exactStart,now);
        acceptedScheduledBooking(customer,category,conflictingHelper,conflictingStart,now);
        acceptedScheduledBooking(customer,category,twentyNineMinuteHelper,twentyNineMinuteStart,now);
        Booking instant=instantBooking(customer,category,new BigDecimal("1.5"));

        assertThat(scheduling.available(exactHelper,instant,now)).isTrue();
        assertThat(scheduling.available(conflictingHelper,instant,now)).isFalse();
        assertThat(scheduling.available(twentyNineMinuteHelper,instant,now)).isFalse();
        assertThat(scheduling.available(uncommittedHelper,instant,now)).isTrue();
        assertThat(scheduling.available(exactHelper,instantBooking(customer,category,new BigDecimal("2")),now)).isFalse();
        var candidates=List.of(exactHelper,conflictingHelper,twentyNineMinuteHelper,uncommittedHelper);
        var bulk=scheduling.available(candidates,instant,now);
        assertThat(bulk).containsExactlyInAnyOrder(exactHelper,uncommittedHelper);
        assertThat(bulk).isEqualTo(candidates.stream()
                .filter(id->scheduling.available(id,instant,now)).collect(java.util.stream.Collectors.toSet()));
    }

    @Test void cancellationReleasesProtectionAndReplacementTransfersIt() {
        long customer=AdminTestSupport.createCustomerUser(db,"ACTIVE");
        long category=category(true);
        long oldHelper=helper(category),newHelper=helper(category);
        Instant now=Instant.now().truncatedTo(ChronoUnit.MICROS);
        Instant scheduledAt=now.plusSeconds(2*60*60-1);
        long scheduledId=acceptedScheduledBooking(customer,category,oldHelper,scheduledAt,now);
        Booking instant=instantBooking(customer,category,new BigDecimal("1.5"));

        assertThat(scheduling.available(oldHelper,instant,now)).isFalse();
        db.update("UPDATE bookings SET status='CANCELLED' WHERE id=?",scheduledId);
        db.update("UPDATE helper_booking_reservations SET released_at=? WHERE booking_id=? AND released_at IS NULL",
                now.atOffset(ZoneOffset.UTC),scheduledId);
        assertThat(scheduling.available(oldHelper,instant,now)).isTrue();

        long replacementId=acceptedScheduledBooking(customer,category,oldHelper,scheduledAt,now);
        db.update("UPDATE bookings SET helper_id=? WHERE id=?",newHelper,replacementId);
        db.update("UPDATE helper_booking_reservations SET helper_id=? WHERE booking_id=?",newHelper,replacementId);
        db.update("UPDATE scheduled_fulfilment_assignments SET helper_id=? WHERE booking_id=?",newHelper,replacementId);
        assertThat(scheduling.available(oldHelper,instant,now)).isTrue();
        assertThat(scheduling.available(newHelper,instant,now)).isFalse();
    }

    @Test void scheduledCandidatesAndCapacityAdmissionRespectLaterCommitments() {
        long customer=AdminTestSupport.createCustomerUser(db,"ACTIVE");
        long category=category(true);
        long conflictingHelper=helper(category),exactHelper=helper(category);
        Instant now=Instant.now().truncatedTo(ChronoUnit.MICROS);
        Instant candidateStart=now.plusSeconds(10*60);
        acceptedScheduledBooking(customer,category,conflictingHelper,candidateStart.plusSeconds(7200-1),now);
        acceptedScheduledBooking(customer,category,exactHelper,candidateStart.plusSeconds(7200),now);
        Booking scheduled=scheduledBooking(customer,category,candidateStart,new BigDecimal("1.5"));

        assertThat(scheduling.available(conflictingHelper,scheduled,now)).isFalse();
        assertThat(scheduling.available(exactHelper,scheduled,now)).isTrue();
        assertThat(scheduling.available(List.of(conflictingHelper,exactHelper),scheduled,now)).containsExactly(exactHelper);

        long capacityHelper=helper(category);
        db.update("INSERT INTO helper_service_areas(helper_id,center,radius_meters,valid_from) VALUES (?,ST_SetSRID(ST_MakePoint(85,20),4326)::geography,5000,?)",
                capacityHelper,now.minusSeconds(3600).atOffset(ZoneOffset.UTC));
        acceptedScheduledBooking(customer,category,capacityHelper,candidateStart.plusSeconds(7200-1),now);
        when(eligibility.checkAll(anyCollection())).thenAnswer(call->{
            var ids=(java.util.Collection<Long>)call.getArgument(0);
            return ids.stream().collect(java.util.stream.Collectors.toMap(id->id,id->new HelperEligibilityService.Eligibility(true,List.of())));
        });

        var estimate=capacity.estimate(category,20,85,candidateStart,new BigDecimal("1.5"),now,null);
        assertThat(estimate.eligibleHelpers()).isZero();
        assertThat(estimate.eligibleHelperIds()).isEmpty();
    }

    private long helper(long category) {
        long helper=AdminTestSupport.createHelperUser(db,"APPROVED");
        db.update("INSERT INTO helper_categories(helper_id,category_id) VALUES (?,?)",helper,category);
        return helper;
    }

    private long acceptedScheduledBooking(long customer,long category,long helper,Instant scheduledAt,Instant now) {
        long booking=db.queryForObject("""
                INSERT INTO bookings(customer_id,helper_id,category_id,booking_type,status,address_text,service_location,
                    assigned_at,scheduled_at,estimated_hours,hourly_rate_snapshot,minimum_hours_snapshot,
                    commission_percent_snapshot,estimate_amount)
                VALUES (?,?,?,'SCHEDULED','ASSIGNED','Accepted scheduled service',
                    ST_SetSRID(ST_MakePoint(85,20),4326)::geography,?,?,1,300,1,10,300) RETURNING id
                """,Long.class,customer,helper,category,now.atOffset(ZoneOffset.UTC),scheduledAt.atOffset(ZoneOffset.UTC));
        db.update("""
                INSERT INTO helper_booking_reservations(booking_id,helper_id,occupied_start,occupied_end,assignment_generation)
                VALUES (?,?,?, ?,0)
                """,booking,helper,scheduledAt.atOffset(ZoneOffset.UTC),scheduledAt.plusSeconds(3600+15*60).atOffset(ZoneOffset.UTC));
        db.update("""
                INSERT INTO scheduled_fulfilment_assignments(booking_id,assignment_generation,helper_id,scheduled_at,
                    reminder_due_at,reconfirmation_due_at,reconfirmation_deadline_at,readiness_due_at)
                VALUES (?,0,?,?,?,?,?,?)
                """,booking,helper,scheduledAt.atOffset(ZoneOffset.UTC),
                scheduledAt.minusSeconds(3600).atOffset(ZoneOffset.UTC),scheduledAt.minusSeconds(3600).atOffset(ZoneOffset.UTC),
                scheduledAt.minusSeconds(2700).atOffset(ZoneOffset.UTC),scheduledAt.minusSeconds(1800).atOffset(ZoneOffset.UTC));
        return booking;
    }

    private Booking instantBooking(long customer,long category,BigDecimal hours) {
        long id=db.queryForObject("""
                INSERT INTO bookings(customer_id,category_id,booking_type,status,address_text,service_location,
                    estimated_hours,hourly_rate_snapshot,minimum_hours_snapshot,commission_percent_snapshot,estimate_amount)
                VALUES (?,?,'INSTANT','SEARCHING','Proposed instant service',
                    ST_SetSRID(ST_MakePoint(85,20),4326)::geography,?,300,1,10,300) RETURNING id
                """,Long.class,customer,category,hours);
        return bookings.find(id,false);
    }

    private Booking scheduledBooking(long customer,long category,Instant start,BigDecimal hours) {
        long id=db.queryForObject("""
                INSERT INTO bookings(customer_id,category_id,booking_type,status,address_text,service_location,scheduled_at,
                    estimated_hours,hourly_rate_snapshot,minimum_hours_snapshot,commission_percent_snapshot,estimate_amount)
                VALUES (?,?,'SCHEDULED','SEARCHING','Proposed scheduled service',ST_SetSRID(ST_MakePoint(85,20),4326)::geography,?,
                    ?,300,1,10,300) RETURNING id
                """,Long.class,customer,category,start.atOffset(ZoneOffset.UTC),hours);
        return bookings.find(id,false);
    }
}
