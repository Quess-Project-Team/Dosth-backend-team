package com.dosth.backend.catalog;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.Mockito.doAnswer;
import com.dosth.backend.admin.AdminTestSupport;
import com.dosth.backend.common.exception.ApiException;
import com.dosth.backend.dto.CustomerMobileDtos.CustomerBookingCreateRequest;
import com.dosth.backend.dto.HelperWorkflowDtos.Booking;
import com.dosth.backend.service.CustomerBookingService;
import com.dosth.backend.service.HelperEligibilityService;
import com.dosth.backend.service.HelperSchedulingService;
import com.dosth.backend.service.ScheduledCapacityAdmissionService;
import com.dosth.backend.service.ScheduledCapacityEstimator;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@TestPropertySource(properties={
        "helper.workflows.enabled=true","helper.workflows.policy-approved=true","helper.workflows.automatic-dispatch=true",
        "helper.workflows.radius-meters=5000","helper.workflows.radius-expansion=2","helper.workflows.batch-size=10",
        "helper.workflows.max-attempts=3","helper.workflows.offer-timeout=60s","helper.workflows.travel-buffer=15m",
        "helper.workflows.scheduled-lead-time=24h","helper.workflows.overtime-timeout=5m",
        "helper.messaging.enabled=true","spring.rabbitmq.listener.simple.auto-startup=false",
        "scheduled-fulfilment.enabled=true","scheduled-fulfilment.policy-approved=true",
        "scheduled-fulfilment.capacity-safety-buffer=0.20"
})
@EnabledIfEnvironmentVariable(named="DOSTH_HELPER_MOBILE_TEST_URL",matches="jdbc:postgresql://127\\.0\\.0\\.1:[0-9]+/dosth_helper_mobile_test_[a-z0-9_]+")
class ScheduledCapacityConcurrencyIntegrationTest extends CatalogApiTestSupport {
    @Autowired CustomerBookingService bookingService;
    @Autowired HelperSchedulingService scheduling;
    @Autowired ScheduledCapacityAdmissionService capacity;
    @Autowired ScheduledCapacityEstimator estimator;
    @Autowired PlatformTransactionManager transactionManager;
    @MockitoSpyBean HelperEligibilityService eligibility;

    private long helper(long category) {
        long id=AdminTestSupport.createHelperUser(db,"APPROVED");
        db.update("INSERT INTO helper_categories(helper_id,category_id) VALUES (?,?)",id,category);
        db.update("INSERT INTO helper_service_areas(helper_id,center,radius_meters,valid_from) VALUES (?,ST_SetSRID(ST_MakePoint(85,20),4326)::geography,5000,now()-interval '1 day')",id);
        return id;
    }

    @Test void configuredAvailabilityWindowsFilterOnlyWhenConfiguredAndMatchScalarChecks() {
        long customer=AdminTestSupport.createCustomerUser(db,"ACTIVE"),category=category(true);
        long unrestricted=helper(category),configuredEmpty=helper(category),configuredMatch=helper(category);
        db.update("INSERT INTO helper_scheduling_preferences(helper_id,availability_configured,updated_at) VALUES (?,true,now()),(?,true,now())",
                configuredEmpty,configuredMatch);
        Instant now=Instant.now().truncatedTo(java.time.temporal.ChronoUnit.MICROS);
        Instant start=now.plusSeconds(2*60*60);
        Booking scheduled=booking(scheduledBooking(customer,category,start),customer,category,start);
        db.update("INSERT INTO helper_availability_windows(helper_id,starts_at,ends_at,zone_id) VALUES (?,?,?,'UTC')",
                configuredMatch,start.atOffset(ZoneOffset.UTC),start.plusSeconds(4*60*60).atOffset(ZoneOffset.UTC));

        var batch=scheduling.available(List.of(unrestricted,configuredEmpty,configuredMatch),scheduled,now);

        assertThat(batch).containsExactlyInAnyOrder(unrestricted,configuredMatch);
        assertThat(batch).isEqualTo(List.of(unrestricted,configuredEmpty,configuredMatch).stream()
                .filter(id->scheduling.available(id,scheduled,now)).collect(java.util.stream.Collectors.toSet()));
    }

    @Test void concurrentAdmissionRespectsTheConfiguredTwentyPercentCapacityBuffer() throws Exception {
        long customer=AdminTestSupport.createCustomerUser(db,"ACTIVE");long category=category(true),task=task(category,true);
        db.update("INSERT INTO category_rates(category_id,hourly_rate,minimum_hours,commission_percent,effective_from) VALUES (?,300,1,10,now()-interval '1 day')",category);
        List<Long> helpers=new ArrayList<>();for(int i=0;i<5;i++)helpers.add(helper(category));
        doAnswer(call->call.<java.util.Collection<Long>>getArgument(0).stream().collect(java.util.stream.Collectors.toMap(
                id->id,id->new HelperEligibilityService.Eligibility(true,List.of())))).when(eligibility).checkAll(anyCollection());

        Instant start=Instant.now().plusSeconds(2*60*60).truncatedTo(java.time.temporal.ChronoUnit.MICROS);
        var ready=new CountDownLatch(5);var release=new CountDownLatch(1);var pool=Executors.newFixedThreadPool(5);
        var accepted=new AtomicInteger();var rejected=new AtomicInteger();var futures=new ArrayList<java.util.concurrent.Future<?>>();
        try {
            for(int i=0;i<5;i++)futures.add(pool.submit(()->{
                ready.countDown();if(!release.await(10,TimeUnit.SECONDS))throw new IllegalStateException("Admission race barrier timed out");
                try {
                    bookingService.createBooking(customer,new CustomerBookingCreateRequest(category,List.of(task),"Capacity fixture",
                            new BigDecimal("20"),new BigDecimal("85"),start.atOffset(ZoneOffset.UTC),BigDecimal.ONE,null));
                    accepted.incrementAndGet();
                } catch(ApiException expected) {if(expected.getCode().equals("SCHEDULED_CAPACITY_UNAVAILABLE"))rejected.incrementAndGet();else throw expected;}
                return null;
            }));
            assertThat(ready.await(10,TimeUnit.SECONDS)).isTrue();release.countDown();
            for(var future:futures)future.get(30,TimeUnit.SECONDS);
        } finally {release.countDown();pool.shutdownNow();pool.awaitTermination(10,TimeUnit.SECONDS);}
        assertThat(accepted).hasValue(4);assertThat(rejected).hasValue(1);
        assertThat(db.queryForObject("SELECT count(*) FROM scheduled_capacity_holds h JOIN bookings b ON b.id=h.booking_id WHERE h.status='ACTIVE' AND b.customer_id=?",Integer.class,customer)).isEqualTo(4);
        assertThat(db.queryForObject("SELECT count(*) FROM bookings WHERE customer_id=? AND booking_type='SCHEDULED' AND scheduled_at=?",Integer.class,customer,start.atOffset(ZoneOffset.UTC))).isEqualTo(4);
    }

    @Test void oneEligibleHelperAdmitsOneDemandAndSerializesConcurrentCustomers() throws Exception {
        long customerA=AdminTestSupport.createCustomerUser(db,"ACTIVE");
        long customerB=AdminTestSupport.createCustomerUser(db,"ACTIVE");
        long category=category(true),task=task(category,true),helper=helper(category);
        db.update("INSERT INTO category_rates(category_id,hourly_rate,minimum_hours,commission_percent,effective_from) VALUES (?,300,1,10,now()-interval '1 day')",category);
        doAnswer(call->call.<java.util.Collection<Long>>getArgument(0).stream().collect(java.util.stream.Collectors.toMap(
                id->id,id->new HelperEligibilityService.Eligibility(true,List.of())))).when(eligibility).checkAll(anyCollection());

        Instant start=Instant.now().plusSeconds(2*60*60).truncatedTo(java.time.temporal.ChronoUnit.MICROS);
        var estimate=estimator.estimate(category,20,85,start,BigDecimal.ONE,Instant.now(),null);
        assertThat(estimate.eligibleHelpers()).isEqualTo(1);
        assertThat(estimate.reservableHelpers()).isEqualTo(1);
        assertThat(estimate.confidence()).isEqualTo("LOW");
        assertThat(estimate.eligibleHelperIds()).containsExactly(helper);

        var ready=new CountDownLatch(2);var release=new CountDownLatch(1);var pool=Executors.newFixedThreadPool(2);
        var accepted=new AtomicInteger();var rejected=new AtomicInteger();
        try {
            var first=pool.submit((java.util.concurrent.Callable<Void>)()->{
                admitScheduled(customerA,category,task,start,ready,release,accepted,rejected);return null;
            });
            var second=pool.submit((java.util.concurrent.Callable<Void>)()->{
                admitScheduled(customerB,category,task,start,ready,release,accepted,rejected);return null;
            });
            assertThat(ready.await(10,TimeUnit.SECONDS)).isTrue();release.countDown();
            first.get(30,TimeUnit.SECONDS);second.get(30,TimeUnit.SECONDS);
        } finally {release.countDown();pool.shutdownNow();pool.awaitTermination(10,TimeUnit.SECONDS);}
        assertThat(accepted).hasValue(1);assertThat(rejected).hasValue(1);
        assertThat(db.queryForObject("SELECT count(*) FROM scheduled_capacity_holds h JOIN bookings b ON b.id=h.booking_id WHERE h.status='ACTIVE' AND b.scheduled_at=?",Integer.class,start.atOffset(ZoneOffset.UTC))).isEqualTo(1);
        assertThat(db.queryForObject("SELECT count(*) FROM bookings WHERE booking_type='SCHEDULED' AND scheduled_at=? AND status='SEARCHING'",Integer.class,start.atOffset(ZoneOffset.UTC))).isEqualTo(1);
    }

    @Test void overlappingFutureReservationsHaveOnlyOneConcurrentWinner() throws Exception {
        long customer=AdminTestSupport.createCustomerUser(db,"ACTIVE"),helper=AdminTestSupport.createHelperUser(db,"APPROVED"),category=category(true);
        Instant start=Instant.now().plusSeconds(2*60*60).truncatedTo(java.time.temporal.ChronoUnit.MICROS);
        long first=scheduledBooking(customer,category,start),second=scheduledBooking(customer,category,start.plusSeconds(30*60));
        var a=booking(first,customer,category,start);var b=booking(second,customer,category,start.plusSeconds(30*60));
        var ready=new CountDownLatch(2);var release=new CountDownLatch(1);var pool=Executors.newFixedThreadPool(2);
        var success=new AtomicInteger();var conflict=new AtomicInteger();
        try {
            var one=pool.submit((java.util.concurrent.Callable<Void>)()->{reserve(helper,a,ready,release,success,conflict);return null;});
            var two=pool.submit((java.util.concurrent.Callable<Void>)()->{reserve(helper,b,ready,release,success,conflict);return null;});
            assertThat(ready.await(10,TimeUnit.SECONDS)).isTrue();release.countDown();one.get(20,TimeUnit.SECONDS);two.get(20,TimeUnit.SECONDS);
        } finally {release.countDown();pool.shutdownNow();pool.awaitTermination(10,TimeUnit.SECONDS);}
        assertThat(success).hasValue(1);assertThat(conflict).hasValue(1);
        assertThat(db.queryForObject("SELECT count(*) FROM helper_booking_reservations WHERE helper_id=? AND released_at IS NULL",Integer.class,helper)).isEqualTo(1);
    }

    @Test void repeatedPostgresReservationRacesNeverCommitOverlappingIntervals() throws Exception {
        long customerA=AdminTestSupport.createCustomerUser(db,"ACTIVE");
        long customerB=AdminTestSupport.createCustomerUser(db,"ACTIVE");
        long helper=AdminTestSupport.createHelperUser(db,"APPROVED"),category=category(true);
        Instant base=Instant.now().plusSeconds(2*60*60).truncatedTo(java.time.temporal.ChronoUnit.MICROS);
        var pool=Executors.newFixedThreadPool(2);
        int iterations=20;
        try {
            for(int i=0;i<iterations;i++) {
                Instant start=base.plusSeconds(i*3L*60*60);
                long firstId=scheduledBooking(customerA,category,start);
                long secondId=scheduledBooking(customerB,category,start.plusSeconds(30*60));
                var firstBooking=booking(firstId,customerA,category,start);
                var secondBooking=booking(secondId,customerB,category,start.plusSeconds(30*60));
                var ready=new CountDownLatch(2);var release=new CountDownLatch(1);
                var success=new AtomicInteger();var conflict=new AtomicInteger();
                var first=pool.submit((java.util.concurrent.Callable<Void>)()->{reserve(helper,firstBooking,ready,release,success,conflict);return null;});
                var second=pool.submit((java.util.concurrent.Callable<Void>)()->{reserve(helper,secondBooking,ready,release,success,conflict);return null;});
                assertThat(ready.await(10,TimeUnit.SECONDS)).isTrue();release.countDown();
                first.get(20,TimeUnit.SECONDS);second.get(20,TimeUnit.SECONDS);
                assertThat(success).as("iteration %s committed reservations",i).hasValue(1);
                assertThat(conflict).as("iteration %s rejected overlapping reservations",i).hasValue(1);
            }
        } finally {pool.shutdownNow();pool.awaitTermination(10,TimeUnit.SECONDS);}
        assertThat(db.queryForObject("SELECT count(*) FROM helper_booking_reservations WHERE helper_id=? AND released_at IS NULL",Integer.class,helper)).isEqualTo(iterations);
        assertThat(db.queryForObject("""
                SELECT count(*) FROM helper_booking_reservations a JOIN helper_booking_reservations b
                  ON a.helper_id=b.helper_id AND a.booking_id<b.booking_id
                 AND a.released_at IS NULL AND b.released_at IS NULL
                 AND tstzrange(a.occupied_start,a.occupied_end,'[)') && tstzrange(b.occupied_start,b.occupied_end,'[)')
                WHERE a.helper_id=?
                """,Integer.class,helper)).isZero();
    }

    @Test void dueSearchHoldsRenewWhileTerminalBookingsRemainUnchanged() {
        long customer=AdminTestSupport.createCustomerUser(db,"ACTIVE"),category=category(true);
        Instant now=Instant.now().truncatedTo(java.time.temporal.ChronoUnit.MICROS);
        Instant scheduled=now.plusSeconds(2*60*60),expiry=now.plusSeconds(60);
        long searching=scheduledBooking(customer,category,scheduled);
        long terminal=scheduledBooking(customer,category,scheduled.plusSeconds(30*60));
        db.update("UPDATE bookings SET status='CANCELLED' WHERE id=?",terminal);
        insertActiveHold(searching,expiry);insertActiveHold(terminal,expiry);

        assertThat(capacity.renewDue(now,10)).isEqualTo(1);
        assertThat(db.queryForObject("SELECT expires_at FROM scheduled_capacity_holds WHERE booking_id=?",java.time.OffsetDateTime.class,searching).toInstant())
                .isEqualTo(now.plusSeconds(600));
        assertThat(db.queryForObject("SELECT expires_at FROM scheduled_capacity_holds WHERE booking_id=?",java.time.OffsetDateTime.class,terminal).toInstant())
                .isEqualTo(expiry);
    }

    private void insertActiveHold(long booking,Instant expiresAt) {
        db.update("""
                INSERT INTO scheduled_capacity_holds(booking_id,category_id,service_location,occupied_start,occupied_end,status,expires_at)
                SELECT id,category_id,service_location,scheduled_at,scheduled_at+interval '1 hour','ACTIVE',?
                FROM bookings WHERE id=?
                """,expiresAt.atOffset(ZoneOffset.UTC),booking);
    }

    private void admitScheduled(long customer,long category,long task,Instant start,CountDownLatch ready,
            CountDownLatch release,AtomicInteger accepted,AtomicInteger rejected) throws Exception {
        ready.countDown();if(!release.await(10,TimeUnit.SECONDS))throw new IllegalStateException("Admission race barrier timed out");
        try {
            bookingService.createBooking(customer,new CustomerBookingCreateRequest(category,List.of(task),"Low-supply capacity fixture",
                    new BigDecimal("20"),new BigDecimal("85"),start.atOffset(ZoneOffset.UTC),BigDecimal.ONE,null));
            accepted.incrementAndGet();
        } catch(ApiException expected) {
            if(expected.getCode().equals("SCHEDULED_CAPACITY_UNAVAILABLE"))rejected.incrementAndGet();else throw expected;
        }
    }

    private void reserve(long helper,Booking booking,CountDownLatch ready,CountDownLatch release,AtomicInteger success,AtomicInteger conflict) throws Exception {
        ready.countDown();if(!release.await(10,TimeUnit.SECONDS))throw new IllegalStateException("Reservation race barrier timed out");
        try {new TransactionTemplate(transactionManager).executeWithoutResult(tx->scheduling.reserve(helper,booking,Instant.now()));success.incrementAndGet();}
        catch(ApiException expected){if(expected.getCode().equals("SCHEDULE_CONFLICT"))conflict.incrementAndGet();else throw expected;}
    }
    private long scheduledBooking(long customer,long category,Instant start) {
        return db.queryForObject("INSERT INTO bookings(customer_id,category_id,booking_type,status,address_text,service_location,scheduled_at,estimated_hours,hourly_rate_snapshot,minimum_hours_snapshot,commission_percent_snapshot,estimate_amount) VALUES (?,?,'SCHEDULED','SEARCHING','Reservation race',ST_SetSRID(ST_MakePoint(85,20),4326)::geography,?,1,300,1,10,300) RETURNING id",Long.class,customer,category,start.atOffset(ZoneOffset.UTC));
    }
    private Booking booking(long id,long customer,long category,Instant start){
        return new Booking(id,customer,null,category,"Reservation","SCHEDULED","SEARCHING","Reservation",20,85,start,
                BigDecimal.ONE,new BigDecimal("300"),null,null,0,null);
    }
}
