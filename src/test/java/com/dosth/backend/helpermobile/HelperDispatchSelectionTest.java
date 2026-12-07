package com.dosth.backend.helpermobile;

import com.dosth.backend.config.HelperWorkflowProperties;
import com.dosth.backend.dto.HelperWorkflowDtos.Booking;
import com.dosth.backend.repository.HelperBookingRepository;
import com.dosth.backend.service.*;
import java.math.BigDecimal;
import java.time.*;
import java.util.*;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.LongStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** Service orchestration only: no Spring context, database, Redis, broker or filesystem resources. */
class HelperDispatchSelectionTest {
    private static final String NEXT="SELECT COALESCE(max(attempt_number),0)+1 FROM helper_dispatch_attempts WHERE booking_id=?";
    private static final String OFFERED="SELECT helper_id FROM helper_job_offers WHERE booking_id=?";
    private static final String OPEN="SELECT EXISTS(SELECT 1 FROM helper_dispatch_attempts WHERE booking_id=? AND status='OPEN')";
    private static final String INSERT_ATTEMPT="INSERT INTO helper_dispatch_attempts(booking_id,attempt_number,radius_meters,status,expires_at) VALUES (?,?,?,'OPEN',?) RETURNING id";
    private static final String INSERT_OFFER="INSERT INTO helper_job_offers(attempt_id,booking_id,helper_id,status,created_at,expires_at) VALUES (?,?,?,'PENDING',?,?)";
    private final JdbcTemplate jdbc=mock(JdbcTemplate.class);
    private final HelperBookingRepository bookings=mock(HelperBookingRepository.class);
    private final HelperNearbyService nearby=mock(HelperNearbyService.class);
    private final HelperSchedulingService schedules=mock(HelperSchedulingService.class);
    private final HelperWorkflowEvents events=mock(HelperWorkflowEvents.class);
    private final Instant now=Instant.parse("2026-12-07T00:00:00Z");
    private final HelperWorkflowProperties policy=new HelperWorkflowProperties(true,true,5000,2,3,2,
        Duration.ofSeconds(60),Duration.ofMinutes(15),Duration.ofHours(24),Duration.ofMinutes(5),120,5,false);
    private final HelperDispatchService dispatch=new HelperDispatchService(jdbc,bookings,nearby,schedules,
        mock(HelperMobileActor.class),mock(HelperEligibilityService.class),mock(HelperMobilePresenceStore.class),
        events,policy,Clock.fixed(now,ZoneOffset.UTC),mock(HelperBookingReadSupport.class));
    private final Booking instant=booking("SEARCHING",null);

    @BeforeEach @SuppressWarnings("unchecked") void defaults(){
        when(bookings.find(1,false)).thenReturn(instant);
        when(bookings.find(1,true)).thenReturn(instant);
        when(jdbc.queryForObject(NEXT,Integer.class,1L)).thenReturn(1);
        when(jdbc.queryForObject(OPEN,Boolean.class,1L)).thenReturn(false);
        when(jdbc.query(eq(OFFERED),any(RowMapper.class),eq(1L))).thenReturn(List.of());
        when(jdbc.queryForObject(eq(INSERT_ATTEMPT),eq(Long.class),anyLong(),anyInt(),anyDouble(),any(OffsetDateTime.class))).thenReturn(7L);
        when(schedules.available(anyLong(),any(Booking.class),eq(now))).thenReturn(true);
        when(nearby.search(anyLong(),anyDouble(),anyDouble(),anyDouble(),anyInt(),anySet(),any())).thenReturn(List.of());
    }

    @Test @SuppressWarnings("unchecked") void discoveryReceivesPreviousOffersAvailabilityRadiusAndBatchBeforeBookingLock(){
        Set<Long> excluded=LongStream.rangeClosed(1,100).boxed().collect(Collectors.toSet());
        when(jdbc.query(eq(OFFERED),any(RowMapper.class),eq(1L))).thenReturn(new ArrayList<>(excluded));
        when(jdbc.queryForObject(NEXT,Integer.class,1L)).thenReturn(2);
        when(schedules.available(List.of(101L,102L),instant,now)).thenReturn(Set.of(101L));
        when(nearby.search(eq(9L),eq(20d),eq(85d),eq(10000d),eq(2),eq(excluded),any())).thenAnswer(call->{
            Function<List<Long>,Set<Long>> availability=call.getArgument(6);
            assertThat(availability.apply(List.of(101L,102L))).containsExactly(101L);
            return List.of(candidate(101,9999));
        });
        dispatch.dispatch(1);
        var order=inOrder(nearby,bookings,schedules);
        order.verify(bookings).find(1,false);
        order.verify(nearby).search(eq(9L),eq(20d),eq(85d),eq(10000d),eq(2),eq(excluded),any());
        order.verify(schedules).available(List.of(101L,102L),instant,now);
        order.verify(bookings).find(1,true);
        order.verify(schedules).available(101,instant,now);
        verify(jdbc).queryForObject(INSERT_ATTEMPT,Long.class,1L,2,10000d,at(now.plusSeconds(60)));
        offered(101);
        verify(events).emit(1L,101L,"dispatch.request",now);
        verify(events).emit(1L,null,"dispatch.timeout",now.plusSeconds(60));
    }

    @Test @SuppressWarnings("unchecked") void authoritativeExclusionsAreRecheckedAfterDiscovery(){
        when(nearby.search(anyLong(),anyDouble(),anyDouble(),anyDouble(),anyInt(),anySet(),any())).thenReturn(List.of(candidate(101,1)));
        when(jdbc.query(eq(OFFERED),any(RowMapper.class),eq(1L))).thenReturn(List.of(),List.of(101L));
        dispatch.dispatch(1);
        verifyNoOffer();
        verify(schedules,never()).available(anyLong(),any(Booking.class),any(Instant.class));
        verify(events).emit(1L,null,"dispatch.timeout",now);
    }

    @Test void authoritativeReservationConflictRemovesASelectedCandidate(){
        candidates(candidate(101,1));
        when(schedules.available(101L,instant,now)).thenReturn(false);
        dispatch.dispatch(1);
        verifyNoOffer();
        verify(events).emit(1L,null,"dispatch.timeout",now);
    }

    @Test void radiusBoundaryIsInclusiveAndOutsideCandidatesCannotBecomeOffers(){
        candidates(candidate(101,5000),candidate(102,5000.001));
        dispatch.dispatch(1);
        offered(101);
        verify(jdbc,times(1)).update(eq(INSERT_OFFER),anyLong(),anyLong(),anyLong(),any(OffsetDateTime.class),any(OffsetDateTime.class));
        verify(schedules,never()).available(eq(102L),any(Booking.class),any(Instant.class));
    }

    @Test void finalBatchPreservesDiscoveryOrderAndNeverExceedsPolicy(){
        candidates(candidate(103,1),candidate(101,2),candidate(102,3));
        dispatch.dispatch(1);
        var order=inOrder(events);
        order.verify(events).emit(1L,103L,"dispatch.request",now);
        order.verify(events).emit(1L,101L,"dispatch.request",now);
        verify(jdbc,times(2)).update(eq(INSERT_OFFER),anyLong(),anyLong(),anyLong(),any(OffsetDateTime.class),any(OffsetDateTime.class));
        verify(schedules,never()).available(eq(102L),any(Booking.class),any(Instant.class));
    }

    @Test void nonSearchingSnapshotDoesNotDiscoverCandidates(){
        when(bookings.find(1,false)).thenReturn(booking("CANCELLED",null));
        dispatch.dispatch(1);
        verifyNoInteractions(nearby,jdbc,schedules,events);
        verify(bookings,never()).find(1,true);
    }

    @Test void concurrentCancellationObservedUnderBookingLockStopsOfferCreation(){
        candidates(candidate(101,1));
        when(bookings.find(1,true)).thenReturn(booking("CANCELLED",null));
        dispatch.dispatch(1);
        verifyNoOffer();
        verify(jdbc,never()).queryForObject(OPEN,Boolean.class,1L);
        verifyNoInteractions(events);
    }

    @Test void existingOpenAttemptPreventsDuplicateDispatch(){
        candidates(candidate(101,1));
        when(jdbc.queryForObject(OPEN,Boolean.class,1L)).thenReturn(true);
        dispatch.dispatch(1);
        verifyNoOffer();
        verify(jdbc,never()).queryForObject(eq(INSERT_ATTEMPT),eq(Long.class),anyLong(),anyInt(),anyDouble(),any(OffsetDateTime.class));
        verifyNoInteractions(events);
    }

    @Test void changedAttemptNumberRequeuesInsteadOfOfferingUsingStaleDiscoveryPolicy(){
        candidates(candidate(101,1));
        when(jdbc.queryForObject(NEXT,Integer.class,1L)).thenReturn(1,2);
        dispatch.dispatch(1);
        verifyNoOffer();
        verify(jdbc,never()).queryForObject(eq(INSERT_ATTEMPT),eq(Long.class),anyLong(),anyInt(),anyDouble(),any(OffsetDateTime.class));
        verify(events).emit(1L,null,"dispatch.work",now);
    }

    @Test void exhaustedPolicySkipsDiscoveryAndTransitionsToNoHelper(){
        when(jdbc.queryForObject(NEXT,Integer.class,1L)).thenReturn(4);
        dispatch.dispatch(1);
        verifyNoInteractions(nearby,schedules);
        verifyNoOffer();
        verify(bookings).transition(1,"SEARCHING","NO_HELPER",now);
        verify(events).emit(1L,2L,"booking.no_helper",now);
    }

    @Test void emptyDiscoverySchedulesImmediateTimeoutWithoutFakeOffers(){
        dispatch.dispatch(1);
        verifyNoOffer();
        verify(jdbc).queryForObject(INSERT_ATTEMPT,Long.class,1L,1,5000d,at(now.plusSeconds(60)));
        verify(events).emit(1L,null,"dispatch.timeout",now);
    }

    @Test void futureScheduledBookingDefersDiscoveryUntilItsPolicyWindow(){
        var future=booking("SEARCHING",now.plus(Duration.ofDays(2)));
        when(bookings.find(1,false)).thenReturn(future);
        dispatch.dispatch(1);
        verifyNoInteractions(nearby,jdbc,schedules);
        verify(bookings,never()).find(1,true);
        verify(events).emit(1L,null,"dispatch.work",now.plus(Duration.ofDays(1)));
    }

    @Test void dueScheduledBookingUsesScheduledContextForAvailabilityAndFinalRecheck(){
        var scheduled=booking("SEARCHING",now.plus(Duration.ofHours(1)));
        when(bookings.find(1,false)).thenReturn(scheduled);
        when(bookings.find(1,true)).thenReturn(scheduled);
        when(schedules.available(List.of(101L),scheduled,now)).thenReturn(Set.of(101L));
        when(nearby.search(anyLong(),anyDouble(),anyDouble(),anyDouble(),anyInt(),anySet(),any())).thenAnswer(call->{
            Function<List<Long>,Set<Long>> available=call.getArgument(6);
            assertThat(available.apply(List.of(101L))).containsExactly(101L);
            return List.of(candidate(101,1));
        });
        dispatch.dispatch(1);
        offered(101);
        verify(schedules).available(101L,scheduled,now);
    }

    @Test void rescheduleObservedUnderLockDefersWithoutCreatingStaleOffers(){
        candidates(candidate(101,1));
        when(bookings.find(1,true)).thenReturn(booking("SEARCHING",now.plus(Duration.ofDays(2))));
        dispatch.dispatch(1);
        verifyNoOffer();
        verify(jdbc,never()).queryForObject(OPEN,Boolean.class,1L);
        verify(events).emit(1L,null,"dispatch.work",now.plus(Duration.ofDays(1)));
    }

    private Booking booking(String state,Instant scheduled){
        return new Booking(1,2,null,9,"Synthetic",scheduled==null?"INSTANT":"SCHEDULED",state,"Synthetic",20,85,scheduled,BigDecimal.ONE,BigDecimal.TEN,null,null);
    }
    private HelperNearbyService.Candidate candidate(long id,double distance){return new HelperNearbyService.Candidate(id,distance,BigDecimal.ONE,1,BigDecimal.TEN);}
    private void candidates(HelperNearbyService.Candidate... candidates){when(nearby.search(anyLong(),anyDouble(),anyDouble(),anyDouble(),anyInt(),anySet(),any())).thenReturn(List.of(candidates));}
    private void offered(long helper){verify(jdbc).update(INSERT_OFFER,7L,1L,helper,at(now),at(now.plusSeconds(60)));}
    private void verifyNoOffer(){verify(jdbc,never()).update(eq(INSERT_OFFER),anyLong(),anyLong(),anyLong(),any(OffsetDateTime.class),any(OffsetDateTime.class));}
    private OffsetDateTime at(Instant value){return value.atOffset(ZoneOffset.UTC);}
}
