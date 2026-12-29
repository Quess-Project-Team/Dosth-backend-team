package com.dosth.backend.service;

import com.dosth.backend.config.GoogleMapsProperties;
import com.dosth.backend.config.HelperMobileProperties;
import com.dosth.backend.config.HelperWorkflowProperties;
import com.dosth.backend.dto.HelperMobileDtos.Location;
import com.dosth.backend.dto.HelperWorkflowDtos.Booking;
import com.dosth.backend.dto.MapsDtos.Coordinates;
import com.dosth.backend.dto.MapsDtos.RoadRoute;
import com.dosth.backend.repository.HelperBookingRepository;
import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Objects;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import static com.dosth.backend.repository.HelperBookingRepository.at;

/** Final, generation-scoped live check. Provider calls run without a database transaction or row lock. */
@Service
@ConditionalOnProperty(name="scheduled-fulfilment.enabled",havingValue="true")
public class ScheduledReadinessService {
    private record Assignment(long bookingId,long customerId,long helperId,long categoryId,String status,int generation,
            Instant scheduledAt,BigDecimal estimatedHours,String reconfirmationStatus,String readinessStatus,
            Instant readinessDueAt,double latitude,double longitude) {}
    private record Due(long bookingId,int generation) {}

    private final JdbcTemplate jdbc;
    private final HelperBookingRepository bookings;
    private final HelperEligibilityService eligibility;
    private final ScheduledAdvanceDiscoveryService advance;
    private final HelperMobilePresenceStore presence;
    private final GoogleMapsClient maps;
    private final GoogleMapsProperties mapsProperties;
    private final HelperWorkflowProperties workflowPolicy;
    private final HelperMobileProperties mobileProperties;
    private final HelperWorkflowEvents events;
    private final Clock clock;
    private final TransactionTemplate transactions;
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    private ScheduledFulfilmentMetrics metrics;

    public ScheduledReadinessService(JdbcTemplate jdbc,HelperBookingRepository bookings,HelperEligibilityService eligibility,
            ScheduledAdvanceDiscoveryService advance,HelperMobilePresenceStore presence,GoogleMapsClient maps,
            GoogleMapsProperties mapsProperties,HelperWorkflowProperties workflowPolicy,HelperMobileProperties mobileProperties,
            HelperWorkflowEvents events,@Qualifier("helperMobileClock") Clock clock,PlatformTransactionManager txManager) {
        this.jdbc=jdbc;this.bookings=bookings;this.eligibility=eligibility;this.advance=advance;this.presence=presence;
        this.maps=maps;this.mapsProperties=mapsProperties;this.workflowPolicy=workflowPolicy;this.mobileProperties=mobileProperties;
        this.events=events;this.clock=clock;this.transactions=new TransactionTemplate(txManager);
    }

    /** Called after the durable outbox consumer commits, so GPS and Maps access never hold database locks. */
    public void verify(long bookingId,int generation) {
        Assignment before=load(bookingId,generation,false);
        if(before==null||!"PENDING".equals(before.readinessStatus()))return;
        Instant now=clock.instant();
        if(before.readinessDueAt().isAfter(now))return;

        ScheduledReadinessDecision.Decision decision;
        Double distance=null;
        Double eta=null;
        if(!"CONFIRMED".equals(before.reconfirmationStatus())) {
            decision=ScheduledReadinessDecision.assess(false,false,false,false,0,workflowPolicy.radiusMeters(),null,now,before.scheduledAt());
        } else if(!eligibility.check(before.helperId()).eligible()) {
            decision=ScheduledReadinessDecision.assess(true,false,false,false,0,workflowPolicy.radiusMeters(),null,now,before.scheduledAt());
        } else {
            Booking booking=asBooking(before);
            if(!advance.eligible(before.helperId(),booking,now)) {
                decision=ScheduledReadinessDecision.assess(true,false,false,false,0,workflowPolicy.radiusMeters(),null,now,before.scheduledAt());
            } else {
                var state=presence.read(before.helperId(),now);
                Location location=state.location();
                boolean fresh=state.online()&&HelperLocationFreshness.isFresh(location,now,mobileProperties);
                if(!fresh) {
                    decision=ScheduledReadinessDecision.assess(true,true,state.online(),false,0,workflowPolicy.radiusMeters(),null,now,before.scheduledAt());
                } else {
                    Coordinates origin=coordinates(location);
                    Coordinates destination=new Coordinates(before.latitude(),before.longitude());
                    distance=distance(origin,destination);
                    RoadRoute road=route(before.helperId(),origin,destination);
                    if(road!=null)eta=road.durationSeconds();

                    Assignment after=load(bookingId,generation,false);
                    if(!sameAssignment(before,after))return;
                    Instant checkedAt=clock.instant();
                    var current=presence.read(before.helperId(),checkedAt);
                    if(!current.online()||!HelperLocationFreshness.isFresh(current.location(),checkedAt,mobileProperties)) {
                        decision=ScheduledReadinessDecision.assess(true,true,current.online(),false,distance,workflowPolicy.radiusMeters(),null,checkedAt,before.scheduledAt());
                        eta=null;
                    } else if(!Objects.equals(current.location().capturedAt(),location.capturedAt())) {
                        Coordinates latest=coordinates(current.location());
                        distance=distance(latest,destination);
                        eta=null; // The available road estimate belongs to the earlier GPS point.
                        decision=ScheduledReadinessDecision.assess(true,true,true,true,distance,workflowPolicy.radiusMeters(),null,checkedAt,before.scheduledAt());
                    } else {
                        decision=ScheduledReadinessDecision.assess(true,true,true,true,distance,workflowPolicy.radiusMeters(),eta,checkedAt,before.scheduledAt());
                    }
                    now=checkedAt;
                }
            }
        }
        persist(before,decision,distance,eta,now);
    }

    /** Recreates a consumed readiness wakeup after a process dies between commit and its after-commit callback. */
    @Scheduled(fixedDelayString="${helper.workflows.recovery-delay-ms:10000}")
    @org.springframework.transaction.annotation.Transactional
    public void recoverDue() {
        Instant now=clock.instant();
        var due=jdbc.query("""
                SELECT a.booking_id,a.assignment_generation FROM scheduled_fulfilment_assignments a
                JOIN bookings b ON b.id=a.booking_id AND b.assignment_generation=a.assignment_generation
                WHERE a.readiness_status='PENDING' AND a.readiness_due_at<=?
                  AND b.booking_type='SCHEDULED' AND b.status IN ('ASSIGNED','EN_ROUTE')
                ORDER BY a.readiness_due_at,a.booking_id FOR UPDATE OF a SKIP LOCKED LIMIT 50
                """,(r,n)->new Due(r.getLong(1),r.getInt(2)),at(now));
        for(Due row:due) {
            long bookingId=row.bookingId();int generation=row.generation();
            boolean outstanding=Boolean.TRUE.equals(jdbc.queryForObject("""
                    SELECT EXISTS(SELECT 1 FROM outbox WHERE aggregate_type='HELPER_MOBILE' AND aggregate_id=?
                      AND event_type='scheduled.readiness.verify' AND helper_consumed_at IS NULL
                      AND status IN ('PENDING','PUBLISHED')
                      AND (payload->>'assignment_generation')::integer=?)
                    """,Boolean.class,bookingId,generation));
            if(!outstanding)events.emit(bookingId,null,"scheduled.readiness.verify",now,generation);
        }
    }

    private void persist(Assignment before,ScheduledReadinessDecision.Decision decision,Double distance,Double eta,Instant now) {
        transactions.executeWithoutResult(tx->{
            // Follow the same Helper/account-before-booking lock order as assignment acceptance and KYC decisions.
            var outcome=decision;
            boolean eligibleNow=true;
            if("READY".equals(outcome.status())) {
                eligibleNow=eligibility.check(before.helperId()).eligible();
                if(!eligibleNow)outcome=new ScheduledReadinessDecision.Decision("UNAVAILABLE","HELPER_INELIGIBLE",true);
            }
            Assignment current=load(before.bookingId(),before.generation(),true);
            if(!sameAssignment(before,current)||!"PENDING".equals(current.readinessStatus())
                    ||current.readinessDueAt().isAfter(now))return;

            if("READY".equals(outcome.status())) {
                if(!eligibleNow||!advance.eligible(before.helperId(),asBooking(current),now)) {
                    outcome=new ScheduledReadinessDecision.Decision("UNAVAILABLE","HELPER_INELIGIBLE",true);
                }
            }
            int changed=jdbc.update("""
                    UPDATE scheduled_fulfilment_assignments
                    SET readiness_status=?,readiness_assessment=?,readiness_distance_meters=?,route_eta_seconds=?,
                        readiness_checked_at=?,updated_at=?
                    WHERE booking_id=? AND assignment_generation=? AND readiness_status='PENDING'
                    """,outcome.status(),outcome.assessment(),distance,eta,at(now),at(now),before.bookingId(),before.generation());
            if(changed==1&&metrics!=null)metrics.record(ScheduledFulfilmentMetrics.Stage.READINESS,
                    "READY".equals(outcome.status())?ScheduledFulfilmentMetrics.Outcome.READY:ScheduledFulfilmentMetrics.Outcome.UNAVAILABLE);
            if(changed==1&&outcome.replacementRequired()&&current.scheduledAt().isAfter(now))
                events.emit(before.bookingId(),null,"scheduled.replacement.requested",now,before.generation());
            LoggerFactory.getLogger(getClass()).info("scheduled_readiness booking={} generation={} status={} assessment={} distance_meters={} route_eta_seconds={}",
                    before.bookingId(),before.generation(),outcome.status(),outcome.assessment(),distance,eta);
        });
    }

    private Assignment load(long bookingId,int generation,boolean lock) {
        String suffix=lock?" FOR UPDATE OF b,a":"";
        List<Assignment> rows=jdbc.query("""
                SELECT b.id,b.customer_id,b.helper_id,b.category_id,b.status::text,b.assignment_generation,b.scheduled_at,
                       b.estimated_hours,a.reconfirmation_status,a.readiness_status,a.readiness_due_at,
                       ST_Y(b.service_location::geometry),ST_X(b.service_location::geometry)
                FROM bookings b JOIN scheduled_fulfilment_assignments a ON a.booking_id=b.id
                WHERE b.id=? AND a.assignment_generation=? AND b.assignment_generation=a.assignment_generation
                """+suffix,(r,n)->new Assignment(r.getLong(1),r.getLong(2),r.getLong(3),r.getLong(4),r.getString(5),r.getInt(6),
                    instant(r.getObject(7)),r.getBigDecimal(8),r.getString(9),r.getString(10),instant(r.getObject(11)),r.getDouble(12),r.getDouble(13)),bookingId,generation);
        if(rows.isEmpty())return null;
        Assignment row=rows.getFirst();
        if(!List.of("ASSIGNED","EN_ROUTE").contains(row.status()))return null;
        return row;
    }

    private boolean sameAssignment(Assignment before,Assignment after) {
        return after!=null&&before.bookingId()==after.bookingId()&&before.generation()==after.generation()
                &&before.helperId()==after.helperId()&&before.scheduledAt().equals(after.scheduledAt())
                &&List.of("ASSIGNED","EN_ROUTE").contains(after.status());
    }

    private Booking asBooking(Assignment a) {
        return new Booking(a.bookingId(),a.customerId(),a.helperId(),a.categoryId(),"","SCHEDULED",a.status(),"",
                a.latitude(),a.longitude(),a.scheduledAt(),a.estimatedHours(),BigDecimal.ZERO,null,null,a.generation(),null);
    }

    private RoadRoute route(long helperId,Coordinates origin,Coordinates destination) {
        if(!mapsProperties.enabled())return null;
        try{return maps.route(helperId,origin,destination);}
        catch(com.dosth.backend.service.MapsProviderException unavailable) {
            LoggerFactory.getLogger(getClass()).debug("scheduled_readiness_route_unavailable reason={}",unavailable.reason());
            return null;
        } catch(com.dosth.backend.common.exception.ApiException unavailable) {
            // Maps user quotas and other bounded provider access failures still permit proximity-only readiness.
            LoggerFactory.getLogger(getClass()).debug("scheduled_readiness_route_unavailable reason={}",unavailable.getCode());
            return null;
        }
    }

    private double distance(Coordinates origin,Coordinates destination) {
        Double meters=jdbc.queryForObject("""
                SELECT ST_Distance(ST_SetSRID(ST_MakePoint(?,?),4326)::geography,
                                   ST_SetSRID(ST_MakePoint(?,?),4326)::geography)
                """,Double.class,origin.longitude(),origin.latitude(),destination.longitude(),destination.latitude());
        if(meters==null||!Double.isFinite(meters)||meters<0)throw new IllegalStateException("Live readiness proximity is unavailable");
        return meters;
    }

    private Coordinates coordinates(Location location){return new Coordinates(location.latitude(),location.longitude());}
    private Instant instant(Object value){return value instanceof OffsetDateTime d?d.toInstant():((Timestamp)value).toInstant();}
}
