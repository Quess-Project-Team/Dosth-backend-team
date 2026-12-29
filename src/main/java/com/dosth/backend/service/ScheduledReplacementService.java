package com.dosth.backend.service;

import com.dosth.backend.config.HelperWorkflowProperties;
import com.dosth.backend.config.ScheduledFulfilmentProperties;
import java.time.Clock;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import static com.dosth.backend.repository.HelperBookingRepository.at;

/** Generation-guarded single-helper replacement; release and next discovery commit atomically. */
@Service
@ConditionalOnProperty(name="scheduled-fulfilment.enabled",havingValue="true")
public class ScheduledReplacementService {
    public record Result(String status,int assignmentGeneration,Instant nextDiscoveryAt) {}
    private record Current(long bookingId,long customerId,long helperId,String bookingStatus,int generation,Instant scheduledAt,String assignmentMode) {}
    private record Ineligible(long bookingId,int generation) {}

    private final JdbcTemplate jdbc;
    private final HelperWorkflowEvents events;
    private final BookingCancellationCleanup cleanup;
    private final ScheduledFulfilmentProperties policy;
    private final HelperWorkflowProperties workflowPolicy;
    private final Clock clock;
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    private ScheduledFulfilmentMetrics metrics;

    public ScheduledReplacementService(JdbcTemplate jdbc,HelperWorkflowEvents events,BookingCancellationCleanup cleanup,
            ScheduledFulfilmentProperties policy,HelperWorkflowProperties workflowPolicy,
            @Qualifier("helperMobileClock") Clock clock) {
        this.jdbc=jdbc;this.events=events;this.cleanup=cleanup;this.policy=policy;this.workflowPolicy=workflowPolicy;this.clock=clock;
    }

    /** Caller owns the booking lock and transaction; stale and duplicate triggers are harmless. */
    @Transactional(propagation=Propagation.MANDATORY)
    public Result replaceCurrent(long bookingId,int expectedGeneration,String reason,Long actorId) {
        Instant now=clock.instant();
        List<Current> rows=jdbc.query("""
                SELECT b.id,b.customer_id,b.helper_id,b.status::text,b.assignment_generation,b.scheduled_at,b.assignment_mode::text
                FROM bookings b JOIN scheduled_fulfilment_assignments a
                  ON a.booking_id=b.id AND a.assignment_generation=b.assignment_generation
                WHERE b.id=? AND b.booking_type='SCHEDULED' AND b.assignment_generation=?
                  AND b.status IN ('ASSIGNED','EN_ROUTE') FOR UPDATE OF b,a
                """,(r,n)->new Current(r.getLong(1),r.getLong(2),r.getLong(3),r.getString(4),r.getInt(5),
                    r.getObject(6,OffsetDateTime.class).toInstant(),r.getString(7)),bookingId,expectedGeneration);
        if(rows.isEmpty())return new Result("STALE_ASSIGNMENT",expectedGeneration,null);
        Current current=rows.getFirst();
        if("DIRECT".equalsIgnoreCase(current.assignmentMode())) {
            String assessment=current.scheduledAt().isAfter(now)?"DIRECT_ASSIGNMENT_CLOSED":"SERVICE_START_REACHED";
            return closeAsNoHelper(current,expectedGeneration,reason,actorId,now,assessment);
        }
        if(!current.scheduledAt().isAfter(now))return closeAsNoHelper(current,expectedGeneration,reason,actorId,now,"SERVICE_START_REACHED");

        jdbc.update("""
                INSERT INTO booking_assignment_history(booking_id,assignment_generation,helper_id,assigned_at,status,occupied_start,occupied_end)
                SELECT b.id,b.assignment_generation,b.helper_id,b.assigned_at,'ASSIGNED',r.occupied_start,r.occupied_end
                FROM bookings b LEFT JOIN helper_booking_reservations r
                  ON r.booking_id=b.id AND r.helper_id=b.helper_id AND r.released_at IS NULL
                WHERE b.id=? AND b.assignment_generation=? ON CONFLICT(booking_id,assignment_generation) DO NOTHING
                """,bookingId,expectedGeneration);
        cleanup.apply(bookingId,now);
        jdbc.update("""
                UPDATE scheduled_fulfilment_assignments
                SET reconfirmation_status=CASE WHEN reconfirmation_status='PENDING' THEN 'UNAVAILABLE' ELSE reconfirmation_status END,
                    readiness_status='UNAVAILABLE',readiness_assessment='ASSIGNMENT_REPLACED',
                    readiness_checked_at=COALESCE(readiness_checked_at,?),updated_at=?
                WHERE booking_id=? AND assignment_generation=?
                """,at(now),at(now),bookingId,expectedGeneration);
        int hold=jdbc.update("""
                INSERT INTO scheduled_capacity_holds(booking_id,category_id,service_location,occupied_start,occupied_end,status,expires_at)
                SELECT b.id,b.category_id,b.service_location,r.occupied_start,r.occupied_end,'ACTIVE',?
                FROM bookings b JOIN helper_booking_reservations r
                  ON r.booking_id=b.id AND r.helper_id=b.helper_id AND r.assignment_generation=?
                WHERE b.id=? AND b.booking_type='SCHEDULED'
                ON CONFLICT(booking_id) DO UPDATE SET category_id=excluded.category_id,service_location=excluded.service_location,
                  occupied_start=excluded.occupied_start,occupied_end=excluded.occupied_end,status='ACTIVE',
                  expires_at=excluded.expires_at,updated_at=?
                """,at(now.plus(policy.capacityHoldTtl())),expectedGeneration,bookingId,at(now));
        if(hold!=1)throw new IllegalStateException("Scheduled replacement could not reacquire durable capacity protection");
        if(actorId!=null)jdbc.update("""
                INSERT INTO booking_lifecycle_incidents(booking_id,assignment_generation,actor_user_id,incident_type,justification)
                VALUES (?,?,?,'SCHEDULED_HELPER_CANCELLATION',?) ON CONFLICT DO NOTHING
                """,bookingId,expectedGeneration,actorId,boundedReason(reason));

        Integer nextGeneration=jdbc.queryForObject("""
                UPDATE bookings SET helper_id=NULL,assigned_at=NULL,status='SEARCHING',assignment_generation=assignment_generation+1,
                    reassignment_count=reassignment_count+1,search_started_at=NULL,validated_arrived_at=NULL,arrived_generation=NULL,
                    customer_ready_at=NULL,customer_ready_generation=NULL,committed_arrival_eta=NULL,committed_eta_generation=NULL,updated_at=?
                WHERE id=? AND booking_type='SCHEDULED' AND status IN ('ASSIGNED','EN_ROUTE')
                  AND assignment_generation=? AND helper_id=? AND scheduled_at>?
                RETURNING assignment_generation
                """,Integer.class,at(now),bookingId,expectedGeneration,current.helperId(),at(now));
        if(nextGeneration==null)throw new IllegalStateException("Scheduled assignment changed during replacement");
        jdbc.update("UPDATE booking_assignment_history SET status='CANCELLED',ended_at=?,reason=? WHERE booking_id=? AND assignment_generation=? AND status='ASSIGNED'",
                at(now),boundedReason(reason),bookingId,expectedGeneration);
        jdbc.update("""
                INSERT INTO booking_events(booking_id,event_type,occurred_at,assignment_generation)
                VALUES (?,'booking.reassigning',?,?)
                """,bookingId,at(now),nextGeneration);
        events.emit(bookingId,current.customerId(),"booking.reassigning",now,nextGeneration);
        Instant discovery=min(now.plus(policy.replacementDiscoveryInterval()),current.scheduledAt());
        events.emit(bookingId,null,"dispatch.work",discovery,nextGeneration);
        if(metrics!=null)metrics.record(ScheduledFulfilmentMetrics.Stage.REPLACEMENT,ScheduledFulfilmentMetrics.Outcome.REPLACED);
        org.slf4j.LoggerFactory.getLogger(getClass()).info(
                "scheduled_replacement_started booking={} previous_generation={} generation={} next_discovery_at={} cause={}",
                bookingId,expectedGeneration,nextGeneration,discovery,reasonCode(reason));
        return new Result("SEARCHING",nextGeneration,discovery);
    }

    private Result closeAsNoHelper(Current current,int generation,String reason,Long actorId,Instant now,String readinessAssessment) {
        jdbc.update("""
                INSERT INTO booking_assignment_history(booking_id,assignment_generation,helper_id,assigned_at,status,occupied_start,occupied_end)
                SELECT b.id,b.assignment_generation,b.helper_id,b.assigned_at,'ASSIGNED',r.occupied_start,r.occupied_end
                FROM bookings b LEFT JOIN helper_booking_reservations r
                  ON r.booking_id=b.id AND r.helper_id=b.helper_id AND r.released_at IS NULL
                WHERE b.id=? AND b.assignment_generation=? ON CONFLICT(booking_id,assignment_generation) DO NOTHING
                """,current.bookingId(),generation);
        cleanup.apply(current.bookingId(),now);
        jdbc.update("UPDATE scheduled_fulfilment_assignments SET reconfirmation_status=CASE WHEN reconfirmation_status='PENDING' THEN 'UNAVAILABLE' ELSE reconfirmation_status END,readiness_status='UNAVAILABLE',readiness_assessment=?,readiness_checked_at=COALESCE(readiness_checked_at,?),updated_at=? WHERE booking_id=? AND assignment_generation=?",
                readinessAssessment,at(now),at(now),current.bookingId(),generation);
        if(actorId!=null)jdbc.update("INSERT INTO booking_lifecycle_incidents(booking_id,assignment_generation,actor_user_id,incident_type,justification) VALUES (?,?,?,'SCHEDULED_HELPER_CANCELLATION',?) ON CONFLICT DO NOTHING",
                current.bookingId(),generation,actorId,boundedReason(reason));
        Integer next=jdbc.queryForObject("""
                UPDATE bookings SET helper_id=NULL,assigned_at=NULL,status='NO_HELPER',assignment_generation=assignment_generation+1,
                    search_started_at=NULL,validated_arrived_at=NULL,arrived_generation=NULL,customer_ready_at=NULL,
                    customer_ready_generation=NULL,committed_arrival_eta=NULL,committed_eta_generation=NULL,updated_at=?
                WHERE id=? AND booking_type='SCHEDULED' AND status IN ('ASSIGNED','EN_ROUTE')
                  AND assignment_generation=? AND helper_id=?
                RETURNING assignment_generation
                """,Integer.class,at(now),current.bookingId(),generation,current.helperId());
        if(next==null)throw new IllegalStateException("Scheduled assignment changed during terminal close");
        jdbc.update("UPDATE booking_assignment_history SET status='CANCELLED',ended_at=?,reason=? WHERE booking_id=? AND assignment_generation=? AND status='ASSIGNED'",
                at(now),boundedReason(reason),current.bookingId(),generation);
        jdbc.update("INSERT INTO booking_events(booking_id,event_type,occurred_at,assignment_generation) VALUES (?,'booking.no_helper',?,?)",
                current.bookingId(),at(now),next);
        jdbc.update("UPDATE scheduled_capacity_holds SET status='RELEASED',updated_at=? WHERE booking_id=? AND status<>'RELEASED'",at(now),current.bookingId());
        events.emit(current.bookingId(),current.customerId(),"booking.no_helper",now,next);
        if(metrics!=null)metrics.record(ScheduledFulfilmentMetrics.Stage.REPLACEMENT,ScheduledFulfilmentMetrics.Outcome.NO_HELPER);
        org.slf4j.LoggerFactory.getLogger(getClass()).info("scheduled_replacement_closed booking={} generation={} mode={} cause={}",
                current.bookingId(),next,current.assignmentMode(),reasonCode(reason));
        return new Result("NO_HELPER",next,null);
    }

    /** Emits generation-scoped replacement requests when KYC or helper profile review changes eligibility. */
    @Transactional(propagation=Propagation.MANDATORY)
    public void helperBecameIneligible(long helperId,String reason) {
        Instant now=clock.instant();
        var rows=jdbc.query("""
                SELECT b.id,b.assignment_generation FROM bookings b
                WHERE b.helper_id=? AND b.booking_type='SCHEDULED' AND b.status IN ('ASSIGNED','EN_ROUTE') AND b.scheduled_at>?
                  AND NOT EXISTS(SELECT 1 FROM outbox o WHERE o.aggregate_type='HELPER_MOBILE' AND o.aggregate_id=b.id
                    AND o.event_type='scheduled.replacement.requested' AND o.helper_consumed_at IS NULL
                    AND o.status IN ('PENDING','PUBLISHED') AND (o.payload->>'assignment_generation')::integer=b.assignment_generation)
                ORDER BY b.scheduled_at,b.id
                """,(r,n)->new Ineligible(r.getLong(1),r.getInt(2)),helperId,at(now));
        for(Ineligible row:rows){
            events.emit(row.bookingId(),null,"scheduled.replacement.requested",now,row.generation());
            org.slf4j.LoggerFactory.getLogger(getClass()).info("scheduled_replacement_requested booking={} generation={} cause={}",
                    row.bookingId(),row.generation(),reasonCode(reason));
        }
    }

    /** Polls account/KYC state changes that do not originate from a booking workflow event. */
    @Scheduled(fixedDelay=60_000)
    @Transactional
    public void recoverIneligibleAssignments() {
        Instant now=clock.instant();
        var rows=jdbc.query("""
                SELECT b.id,b.assignment_generation FROM bookings b
                JOIN scheduled_fulfilment_assignments a
                  ON a.booking_id=b.id AND a.assignment_generation=b.assignment_generation
                JOIN helper_profiles h ON h.user_id=b.helper_id
                JOIN users u ON u.id=h.user_id
                LEFT JOIN helper_kyc_applications k ON k.helper_id=h.user_id
                LEFT JOIN helper_booking_reservations r ON r.booking_id=b.id AND r.helper_id=b.helper_id AND r.released_at IS NULL
                WHERE b.booking_type='SCHEDULED' AND b.status IN ('ASSIGNED','EN_ROUTE') AND b.scheduled_at>?
                  AND (u.role<>'HELPER' OR u.status<>'ACTIVE' OR h.approval_status<>'APPROVED'
                    OR k.status IS DISTINCT FROM 'APPROVED'
                    OR NOT EXISTS(SELECT 1 FROM helper_categories hc JOIN categories c ON c.id=hc.category_id AND c.active
                                  WHERE hc.helper_id=b.helper_id AND hc.category_id=b.category_id)
                    OR NOT EXISTS(SELECT 1 FROM helper_service_areas s WHERE s.helper_id=b.helper_id AND s.active
                                  AND s.valid_from<=b.scheduled_at AND (s.valid_until IS NULL OR s.valid_until>=b.scheduled_at)
                                  AND ST_DWithin(s.center,b.service_location,s.radius_meters))
                    OR r.booking_id IS NULL
                    OR (EXISTS(SELECT 1 FROM helper_scheduling_preferences p WHERE p.helper_id=b.helper_id AND p.availability_configured)
                        AND NOT EXISTS(SELECT 1 FROM helper_availability_windows w WHERE w.helper_id=b.helper_id
                          AND w.starts_at<=r.occupied_start AND w.ends_at>=r.occupied_end))
                    OR EXISTS(SELECT 1 FROM bookings x WHERE x.helper_id=b.helper_id AND x.id<>b.id
                      AND x.status IN ('ASSIGNED','EN_ROUTE','STARTED')
                      AND NOT EXISTS(SELECT 1 FROM helper_booking_reservations xr WHERE xr.booking_id=x.id AND xr.released_at IS NULL)
                      AND (x.status='STARTED' OR (COALESCE(x.scheduled_at,x.assigned_at,x.created_at)<r.occupied_end
                        AND COALESCE(x.scheduled_at,x.assigned_at,x.created_at)+(x.estimated_hours*3600+?)*interval '1 second'>r.occupied_start))))
                  AND NOT EXISTS(SELECT 1 FROM outbox o WHERE o.aggregate_type='HELPER_MOBILE' AND o.aggregate_id=b.id
                    AND o.event_type='scheduled.replacement.requested' AND o.helper_consumed_at IS NULL
                    AND o.status IN ('PENDING','PUBLISHED') AND (o.payload->>'assignment_generation')::integer=b.assignment_generation)
                ORDER BY b.scheduled_at,b.id LIMIT 100
                """,(r,n)->new Ineligible(r.getLong(1),r.getInt(2)),at(now),workflowPolicy.travelBuffer().toSeconds());
        for(Ineligible row:rows)events.emit(row.bookingId(),null,"scheduled.replacement.requested",now,row.generation());
    }

    private Instant min(Instant left,Instant right){return left.isBefore(right)?left:right;}
    private String boundedReason(String reason){
        String value=reason==null||reason.isBlank()?"Scheduled helper is unavailable":reason.trim();
        return value.length()>500?value.substring(0,500):value;
    }
    private String reasonCode(String reason){return reason==null||reason.isBlank()?"UNAVAILABLE":reason.replaceAll("[^A-Za-z0-9_:-]","_").substring(0,Math.min(reason.length(),60));}
}
