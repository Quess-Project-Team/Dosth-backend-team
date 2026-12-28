package com.dosth.backend.service;

import com.dosth.backend.config.HelperWorkflowProperties;
import com.dosth.backend.config.ScheduledFulfilmentProperties;
import com.dosth.backend.dto.HelperWorkflowDtos.Booking;
import com.dosth.backend.repository.HelperBookingRepository;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.*;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import static com.dosth.backend.repository.HelperBookingRepository.at;

/** Advance discovery uses helper-declared areas and never consults current GPS or online presence. */
@Service
@ConditionalOnProperty(name="scheduled-fulfilment.enabled",havingValue="true")
public class ScheduledAdvanceDiscoveryService {
    private final JdbcTemplate jdbc;
    private final HelperBookingRepository bookings;
    private final HelperEligibilityService eligibility;
    private final HelperSchedulingService schedules;
    private final HelperWorkflowEvents events;
    private final ScheduledHelperRankingService ranking;
    private final HelperWorkflowProperties helperPolicy;
    private final ScheduledFulfilmentProperties policy;
    private final Clock clock;
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    private BookingAssignmentLifecycle lifecycle;

    public ScheduledAdvanceDiscoveryService(JdbcTemplate jdbc, HelperBookingRepository bookings,
            HelperEligibilityService eligibility, HelperSchedulingService schedules, HelperWorkflowEvents events,
            ScheduledHelperRankingService ranking, HelperWorkflowProperties helperPolicy, ScheduledFulfilmentProperties policy,
            @Qualifier("helperMobileClock") Clock clock) {
        this.jdbc=jdbc; this.bookings=bookings; this.eligibility=eligibility; this.schedules=schedules;
        this.events=events; this.ranking=ranking; this.helperPolicy=helperPolicy; this.policy=policy; this.clock=clock;
    }

    @Transactional public void discover(long bookingId) {
        Booking snapshot=bookings.find(bookingId,false);
        if (!"SEARCHING".equals(snapshot.status()) || snapshot.scheduledAt()==null) return;
        Instant now=clock.instant();
        if (!snapshot.scheduledAt().isAfter(now)) { closeUnfulfilled(snapshot,now); return; }
        if (openAttempt(bookingId)) return;

        var candidates=eligibleCandidates(snapshot,now);
        var approved=eligibility.checkAll(candidates);
        List<Long> eligible=candidates.stream().filter(id->approved.get(id)!=null&&approved.get(id).eligible())
                .sorted().toList();
        if (eligible.isEmpty()) { retryAt(snapshot,now); return; }

        Booking current=bookings.find(bookingId,true);
        now=clock.instant();
        if (!"SEARCHING".equals(current.status()) || current.scheduledAt()==null) return;
        if (!current.scheduledAt().isAfter(now)) { closeUnfulfilled(current,now); return; }
        if (openAttempt(bookingId)) return;

        Instant decisionTime=now;
        var refreshed=eligibleCandidates(current,decisionTime);
        var currentEligibility=eligibility.checkAll(refreshed);
        var available=schedules.available(refreshed,current,decisionTime);
        var ranked=ranking.rank(refreshed.stream().filter(id->currentEligibility.get(id)!=null&&currentEligibility.get(id).eligible())
                .filter(available::contains).toList(),current);
        var selected=ranked.stream().limit(Math.min(250,helperPolicy.batchSize()))
                .map(ScheduledHelperRanker.Ranked::helperId).toList();
        if (selected.isEmpty()) { retryAt(current,now); return; }

        Instant expires=min(now.plus(policy.offerExpiration()),current.scheduledAt());
        int generation=current.assignmentGeneration();
        int attemptNumber=jdbc.queryForObject("SELECT COALESCE(max(attempt_number),0)+1 FROM helper_dispatch_attempts WHERE booking_id=? AND assignment_generation=?",Integer.class,bookingId,generation);
        long attempt=jdbc.queryForObject("""
                INSERT INTO helper_dispatch_attempts(booking_id,assignment_generation,attempt_number,radius_meters,status,expires_at)
                VALUES (?,?,?,100000,'OPEN',?) RETURNING id
                """,Long.class,bookingId,generation,attemptNumber,at(expires));
        for(long helper:selected){
            jdbc.update("""
                    INSERT INTO helper_job_offers(attempt_id,booking_id,helper_id,status,created_at,expires_at,assignment_generation)
                    VALUES (?,?,?,'PENDING',?,?,?) ON CONFLICT(attempt_id,helper_id) DO NOTHING
                    """,attempt,bookingId,helper,at(now),at(expires),generation);
            events.emit(bookingId,helper,"dispatch.request",now,generation);
        }
        events.emit(bookingId,null,"dispatch.timeout",expires,generation);
        org.slf4j.LoggerFactory.getLogger(getClass()).info("scheduled_advance_offers booking={} generation={} count={} expires_at={}",
                bookingId,generation,selected.size(),expires);
    }

    @Transactional public void timeout(long bookingId) {
        Booking b=bookings.find(bookingId,true);
        if (!"SEARCHING".equals(b.status()) || b.scheduledAt()==null) return;
        Instant now=clock.instant();
        int expired=jdbc.update("""
                UPDATE helper_dispatch_attempts SET status='EXPIRED' WHERE booking_id=? AND assignment_generation=? AND status='OPEN'
                  AND (expires_at<=? OR NOT EXISTS(SELECT 1 FROM helper_job_offers o WHERE o.attempt_id=helper_dispatch_attempts.id
                      AND o.status='PENDING' AND o.expires_at>?))
                """,bookingId,b.assignmentGeneration(),at(now),at(now));
        if(expired==0) return;
        jdbc.update("UPDATE helper_job_offers SET status='EXPIRED',responded_at=? WHERE booking_id=? AND assignment_generation=? AND status='PENDING'",at(now),bookingId,b.assignmentGeneration());
        retryAt(b,now);
    }

    /** Acceptance rechecks the declared service area without using live coordinates. */
    public boolean eligible(long helperId,Booking b,Instant now) {
        if (b.scheduledAt()==null || !b.scheduledAt().isAfter(now)) return false;
        boolean area=Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT EXISTS(SELECT 1 FROM helper_categories hc JOIN categories c ON c.id=hc.category_id AND c.active
                    JOIN helper_service_areas a ON a.helper_id=hc.helper_id AND a.active
                    WHERE hc.helper_id=? AND hc.category_id=? AND a.valid_from<=? AND (a.valid_until IS NULL OR a.valid_until>=?)
                      AND ST_DWithin(a.center,ST_SetSRID(ST_MakePoint(?,?),4326)::geography,a.radius_meters))
                """,Boolean.class,helperId,b.categoryId(),at(b.scheduledAt()),at(b.scheduledAt()),b.longitude(),b.latitude()));
        return area && schedules.available(helperId,b,now);
    }

    private List<Long> eligibleCandidates(Booking b,Instant now) {
        return jdbc.query("""
                SELECT DISTINCT h.user_id FROM helper_profiles h JOIN users u ON u.id=h.user_id
                JOIN helper_categories hc ON hc.helper_id=h.user_id JOIN categories c ON c.id=hc.category_id
                JOIN helper_service_areas a ON a.helper_id=h.user_id AND a.active
                WHERE hc.category_id=? AND c.active AND u.role='HELPER' AND u.status='ACTIVE' AND h.approval_status='APPROVED'
                  AND a.valid_from<=? AND (a.valid_until IS NULL OR a.valid_until>=?)
                  AND ST_DWithin(a.center,ST_SetSRID(ST_MakePoint(?,?),4326)::geography,a.radius_meters)
                  AND (NOT EXISTS(SELECT 1 FROM helper_scheduling_preferences p WHERE p.helper_id=h.user_id AND p.availability_configured)
                       OR EXISTS(SELECT 1 FROM helper_availability_windows w WHERE w.helper_id=h.user_id AND w.starts_at<=? AND w.ends_at>=?))
                  AND NOT EXISTS(SELECT 1 FROM helper_job_offers prior WHERE prior.booking_id=? AND prior.helper_id=h.user_id)
                  AND NOT EXISTS(SELECT 1 FROM helper_booking_reservations r WHERE r.helper_id=h.user_id AND r.released_at IS NULL
                       AND r.occupied_start<? AND r.occupied_end>?)
                  AND NOT EXISTS(SELECT 1 FROM bookings x WHERE x.helper_id=h.user_id AND x.id<>? AND x.status IN ('ASSIGNED','EN_ROUTE','STARTED')
                       AND NOT EXISTS(SELECT 1 FROM helper_booking_reservations r WHERE r.booking_id=x.id AND r.released_at IS NULL)
                       AND (x.status='STARTED' OR (COALESCE(x.scheduled_at,x.assigned_at,x.created_at)<? AND
                           COALESCE(x.scheduled_at,x.assigned_at,x.created_at)+(x.estimated_hours*3600+?)*interval '1 second'>?)))
                ORDER BY h.user_id
                """,(r,n)->r.getLong(1),b.categoryId(),at(b.scheduledAt()),at(b.scheduledAt()),b.longitude(),b.latitude(),
                at(b.scheduledAt()),at(end(b)),b.id(),at(end(b)),at(b.scheduledAt()),b.id(),at(end(b)),
                helperPolicy.travelBuffer().toSeconds(),at(b.scheduledAt()));
    }

    private boolean openAttempt(long bookingId) {
        return Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS(SELECT 1 FROM helper_dispatch_attempts WHERE booking_id=? AND status='OPEN')",Boolean.class,bookingId));
    }
    private void retryAt(Booking b,Instant now) {
        if (!b.scheduledAt().isAfter(now)) { closeUnfulfilled(b,now); return; }
        events.emit(b.id(),null,"dispatch.work",min(now.plus(policy.discoveryRetryInterval()),b.scheduledAt()),b.assignmentGeneration());
    }
    private void closeUnfulfilled(Booking b,Instant now) {
        if (lifecycle!=null&&lifecycle.enabled()) lifecycle.stopSearch(b.id(),now);
        int changed=jdbc.update("UPDATE bookings SET status='NO_HELPER',updated_at=? WHERE id=? AND status='SEARCHING' AND booking_type='SCHEDULED' AND scheduled_at<=?",
                at(now),b.id(),at(now));
        if(changed==1){
            jdbc.update("INSERT INTO booking_events(booking_id,event_type,occurred_at,assignment_generation) VALUES (?,'booking.no_helper',?,?)",b.id(),at(now),b.assignmentGeneration());
            events.emit(b.id(),b.customerId(),"booking.no_helper",now,b.assignmentGeneration());
        }
    }
    private Instant end(Booking b){return b.scheduledAt().plusSeconds(b.estimatedHours().multiply(java.math.BigDecimal.valueOf(3600))
            .setScale(0,java.math.RoundingMode.CEILING).longValueExact()).plus(helperPolicy.travelBuffer());}
    private Instant min(Instant first,Instant second){return first.isBefore(second)?first:second;}
}
