package com.dosth.backend.service;

import com.dosth.backend.common.exception.ApiException;
import com.dosth.backend.config.HelperWorkflowProperties;
import com.dosth.backend.dto.HelperWorkflowDtos.Booking;
import com.dosth.backend.repository.HelperBookingRepository;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;
import java.math.BigDecimal;
import java.time.*;
import java.util.*;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import static com.dosth.backend.repository.HelperBookingRepository.at;

/** Approved pre-service policy. Assessment never claims provider collection or invents settlement splits. */
@Service
@ConditionalOnProperty(name="helper.workflows.enabled",havingValue="true")
public class BookingAssignmentLifecycle {
    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record CancellationResult(long id,long bookingId,String status,int assignmentGeneration,
            BigDecimal cancellationFee,String waiverReason,boolean reassignmentRequested){}
    private final JdbcTemplate jdbc;private final HelperBookingRepository bookings;private final HelperWorkflowActor actors;
    private final BookingCancellationCleanup cleanup;private final HelperWorkflowEvents events;private final HelperWorkflowProperties policy;
    private final HelperMobilePresenceStore presence;private final Clock clock;
    @org.springframework.beans.factory.annotation.Autowired
    private KycActorService administrativeActors;
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    private com.dosth.backend.config.HelperMobileProperties mobileProperties;
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    private com.dosth.backend.config.ScheduledFulfilmentProperties scheduledPolicy;
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    private ScheduledReplacementService scheduledReplacement;
    public BookingAssignmentLifecycle(JdbcTemplate jdbc,HelperBookingRepository bookings,HelperWorkflowActor actors,
            BookingCancellationCleanup cleanup,HelperWorkflowEvents events,HelperWorkflowProperties policy,
            HelperMobilePresenceStore presence,@Qualifier("helperMobileClock") Clock clock){
        this.jdbc=jdbc;this.bookings=bookings;this.actors=actors;this.cleanup=cleanup;this.events=events;this.policy=policy;this.presence=presence;this.clock=clock;
    }
    public boolean enabled(){return policy.lifecycle().enabled();}
    @Transactional public void verifyWaiver(Authentication auth,long id,int expected,String reason,String justification){
        if(!enabled())throw conflict("LIFECYCLE_NOT_ENABLED","The approved lifecycle is not activated");
        long admin=administrativeActors.admin(auth);var b=bookings.find(id,true);requireGeneration(id,expected);
        if(!Set.of("SEARCHING","ASSIGNED","EN_ROUTE").contains(b.status()))throw conflict("BOOKING_CLOSED","Waiver evidence must be recorded before cancellation");
        if(!Set.of("PLATFORM_FAILURE","HELPER_UNAVAILABLE").contains(reason)||justification==null||justification.isBlank()||justification.length()>500)
            throw new ApiException(HttpStatus.BAD_REQUEST,"INVALID_WAIVER_EVIDENCE","Verified reason and justification are required");
        int changed=jdbc.update("INSERT INTO booking_cancellation_waivers(booking_id,assignment_generation,reason,verified_by,justification) VALUES (?,?,?,?,?) ON CONFLICT DO NOTHING",id,expected,reason,admin,justification.trim());
        if(changed==1)bookings.event(id,admin,"cancellation.waiver_verified",clock.instant());
    }
    @Transactional public String requestSupportTermination(Authentication auth,long id,int expected,String reason){
        if(!enabled())throw conflict("LIFECYCLE_NOT_ENABLED","The approved lifecycle is not activated");
        var actor=actors.participant(auth,true);var b=bookings.owned(actor,id,true);requireGeneration(id,expected);
        if(!b.status().equals("STARTED"))throw conflict("SUPPORT_TERMINATION_NOT_APPLICABLE","Emergency support termination is for an active service");
        if(reason==null||reason.isBlank()||reason.length()>500)throw new ApiException(HttpStatus.BAD_REQUEST,"INVALID_REASON","A support justification is required");
        int changed=jdbc.update("INSERT INTO booking_lifecycle_incidents(booking_id,assignment_generation,actor_user_id,incident_type,justification) VALUES (?,?,?,'SUPPORT_TERMINATION_REQUEST',?) ON CONFLICT DO NOTHING",id,expected,actor.id(),reason.trim());
        if(changed==1){bookings.event(id,actor.id(),"support.termination_requested",clock.instant());events.emit(id,b.customerId(),"support.termination_requested",clock.instant(),expected);}
        return "SUPPORT_REVIEW_REQUIRED";
    }
    public int generation(long id){return enabled()?jdbc.queryForObject("SELECT assignment_generation FROM bookings WHERE id=?",Integer.class,id):0;}
    public void requireGeneration(long id,Integer expected){if(expected!=null&&expected!=generation(id))throw conflict("STALE_ASSIGNMENT","The assignment has changed; reconcile the booking");}
    @Transactional public CancellationResult cancel(Authentication auth,long id,String reason,Integer expectedGeneration,String kind){
        if(!enabled())throw conflict("LIFECYCLE_NOT_ENABLED","The approved lifecycle is not activated");
        if(reason==null||reason.isBlank()||reason.length()>500)throw new ApiException(HttpStatus.BAD_REQUEST,"INVALID_REASON","A cancellation justification of at most 500 characters is required");
        String mode=kind==null?"NORMAL":kind;
        if(!Set.of("NORMAL","EXCEPTIONAL","CUSTOMER_NO_SHOW").contains(mode))throw conflict("INVALID_CANCELLATION_KIND","Unsupported cancellation kind");
        var actor=actors.participant(auth,true);Booking b=bookings.find(id,true);int generation=generation(id);
        if(actor.role().equals("CUSTOMER")&&b.customerId()!=actor.id())throw missing();
        if(actor.role().equals("HELPER")&&!Objects.equals(b.helperId(),actor.id())){
            boolean retry=Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS(SELECT 1 FROM booking_assignment_history WHERE booking_id=? AND helper_id=? AND status='CANCELLED' AND (?::integer IS NULL OR assignment_generation=?))",Boolean.class,id,actor.id(),expectedGeneration,expectedGeneration));
            if(retry)return result(b,BigDecimal.ZERO,"HELPER_CANCELLED");
            throw missing();
        }
        requireGeneration(id,expectedGeneration);
        if(b.status().equals("CANCELLED")||b.status().equals("NO_HELPER")){
            var fee=jdbc.queryForList("SELECT fee_amount,waiver_reason FROM cancellations WHERE booking_id=? ORDER BY id DESC LIMIT 1",id);
            return result(b,fee.isEmpty()?BigDecimal.ZERO:(BigDecimal)fee.getFirst().get("fee_amount"),fee.isEmpty()?null:(String)fee.getFirst().get("waiver_reason"));
        }
        if(!Set.of("SEARCHING","ASSIGNED","EN_ROUTE").contains(b.status()))throw conflict("SUPPORT_ASSISTANCE_REQUIRED","Normal cancellation is unavailable after service commencement or closure");
        if(Boolean.TRUE.equals(jdbc.queryForObject("""
            SELECT EXISTS(SELECT 1 FROM job_sessions WHERE booking_id=? AND (otp_verified_at IS NOT NULL OR started_at IS NOT NULL OR ended_at IS NOT NULL))
                OR EXISTS(SELECT 1 FROM billing_records WHERE booking_id=?) OR EXISTS(SELECT 1 FROM payments WHERE booking_id=?)
                OR EXISTS(SELECT 1 FROM ledger_entries WHERE booking_id=?)
            """,Boolean.class,id,id,id,id)))throw conflict("CANCELLATION_SETTLEMENT_REVIEW_REQUIRED","Service or financial records require authorized settlement review");
        Instant now=clock.instant();var metadata=jdbc.queryForMap("SELECT * FROM bookings WHERE id=?",id);
        Instant arrival=timestamp(metadata.get("validated_arrived_at"));
        boolean arrived=arrival!=null&&Objects.equals(metadata.get("arrived_generation"),generation);
        if(actor.role().equals("HELPER")){
            if(b.helperId()==null||b.status().equals("SEARCHING"))throw missing();
            if(arrived&&mode.equals("NORMAL"))throw conflict("EXCEPTIONAL_JUSTIFICATION_REQUIRED","After validated arrival, use an explicit exceptional cancellation or validated no-show");
            if(mode.equals("CUSTOMER_NO_SHOW")&&(!arrived||now.isBefore(arrival.plus(policy.lifecycle().noShowWait()))))
                throw conflict("NO_SHOW_WAIT_REQUIRED","The server-validated arrival waiting period has not elapsed");
            if(mode.equals("CUSTOMER_NO_SHOW"))requireArrivalEvidence(actor.id(),id,now);
            return reassign(b,actor.id(),generation,reason.trim(),mode,now);
        }
        BigDecimal fee=BigDecimal.ZERO;String waiver=null;
        if(!b.status().equals("SEARCHING")){
            if(arrived)fee=policy.lifecycle().arrivedFee();
            else if(b.status().equals("EN_ROUTE"))fee=policy.lifecycle().enRouteFee();
            else{
                Instant assigned=timestamp(metadata.get("assigned_at"));
                if(assigned==null)waiver="ASSIGNMENT_TIMESTAMP_UNAVAILABLE";
                else if(Duration.between(assigned,now).compareTo(policy.lifecycle().freeCancellationWindow())>0)fee=policy.lifecycle().assignedFee();
            }
            if(fee.signum()>0){waiver=waiver(b,generation,metadata,now);if(waiver!=null)fee=BigDecimal.ZERO;}
        }
        recordCancellation(b,actor.id(),generation,reason.trim(),fee,waiver,now);
        bookings.transition(id,b.status(),"CANCELLED",now);
        cleanup.apply(id,now);stopSearch(id,now);
        jdbc.update("UPDATE booking_assignment_history SET status='CANCELLED',ended_at=?,reason=? WHERE booking_id=? AND assignment_generation=? AND status='ASSIGNED'",at(now),reason.trim(),id,generation);
        bookings.event(id,actor.id(),"booking.cancelled",now);
        cleanup.notifyParticipants(id,b.customerId(),b.helperId(),now);
        return result(bookings.find(id,false),fee,waiver);
    }
    private String waiver(Booking b,int generation,Map<String,Object> metadata,Instant now){
        var verified=jdbc.queryForList("SELECT reason FROM booking_cancellation_waivers WHERE booking_id=? AND assignment_generation=? ORDER BY verified_at DESC LIMIT 1",String.class,b.id(),generation);
        if(!verified.isEmpty())return verified.getFirst();
        if(b.helperId()!=null){
            boolean active=Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS(SELECT 1 FROM users u JOIN helper_profiles h ON h.user_id=u.id WHERE u.id=? AND u.role='HELPER' AND u.status='ACTIVE' AND h.approval_status='APPROVED')",Boolean.class,b.helperId()));
            if(!active||!presence.read(b.helperId(),now).online())return "HELPER_UNAVAILABLE";
        }
        Instant eta=timestamp(metadata.get("committed_arrival_eta"));
        if(eta!=null&&Objects.equals(metadata.get("committed_eta_generation"),generation)&&!now.isBefore(eta.plus(policy.lifecycle().delayWaiverThreshold())))return "EXCESSIVE_HELPER_DELAY";
        return null;
    }
    private CancellationResult reassign(Booking b,long helper,int generation,String reason,String kind,Instant now){
        boolean direct=Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS(SELECT 1 FROM bookings WHERE id=? AND assignment_mode='DIRECT')",Boolean.class,b.id()));
        if(!direct&&scheduledPolicy!=null&&scheduledPolicy.enabled()&&b.scheduledAt()!=null&&b.scheduledAt().isAfter(now)&&scheduledReplacement!=null){
            scheduledReplacement.replaceCurrent(b.id(),generation,reason,helper);
            return result(bookings.find(b.id(),false),BigDecimal.ZERO,"HELPER_CANCELLED");
        }
        jdbc.update("""
            INSERT INTO booking_assignment_history(booking_id,assignment_generation,helper_id,assigned_at,status,occupied_start,occupied_end)
            SELECT b.id,b.assignment_generation,b.helper_id,b.assigned_at,'ASSIGNED',r.occupied_start,r.occupied_end
            FROM bookings b LEFT JOIN helper_booking_reservations r ON r.booking_id=b.id WHERE b.id=?
            ON CONFLICT(booking_id,assignment_generation) DO NOTHING
            """,b.id());
        // The booking remains active. Assignment cancellation belongs in generation history,
        // preserving the legacy one-terminal-cancellation-per-booking constraint and Admin joins.
        jdbc.update("INSERT INTO booking_lifecycle_incidents(booking_id,assignment_generation,actor_user_id,incident_type,justification) VALUES (?,?,?,?,?) ON CONFLICT DO NOTHING",
            b.id(),generation,helper,kind.equals("CUSTOMER_NO_SHOW")?"CUSTOMER_NO_SHOW":kind.equals("EXCEPTIONAL")?"EXCEPTIONAL_HELPER_CANCELLATION":"HELPER_CANCELLATION",reason);
        jdbc.update("UPDATE booking_assignment_history SET status='CANCELLED',ended_at=?,reason=? WHERE booking_id=? AND assignment_generation=?",at(now),reason,b.id(),generation);
        bookings.event(b.id(),helper,"assignment.cancelled",now);events.emit(b.id(),helper,"assignment.cancelled",now);
        cleanup.apply(b.id(),now);
        int used=jdbc.queryForObject("SELECT reassignment_count FROM bookings WHERE id=?",Integer.class,b.id());
        boolean scheduled=scheduledPolicy!=null&&scheduledPolicy.enabled()&&b.scheduledAt()!=null;
        boolean retry=!direct&&(scheduled?b.scheduledAt().isAfter(now):used<policy.lifecycle().maxReassignments()&&!searchExpired(b.id(),now));
        jdbc.update("""
            UPDATE bookings SET helper_id=NULL,assigned_at=NULL,assignment_generation=assignment_generation+1,
                reassignment_count=?,status=?::booking_status,search_started_at=?,validated_arrived_at=NULL,arrived_generation=NULL,
                customer_ready_at=NULL,customer_ready_generation=NULL,committed_arrival_eta=NULL,committed_eta_generation=NULL,updated_at=? WHERE id=?
            """,retry?used+1:used,retry?"SEARCHING":"NO_HELPER",retry?at(now):null,at(now),b.id());
        events.emit(b.id(),b.customerId(),retry?"booking.reassigning":"booking.no_helper",now);
        if(retry)events.emit(b.id(),null,"dispatch.work",now);
        return result(bookings.find(b.id(),false),BigDecimal.ZERO,"HELPER_CANCELLED");
    }
    private long recordCancellation(Booking b,long actor,int generation,String reason,BigDecimal fee,String waiver,Instant now){
        return jdbc.queryForObject("""
            INSERT INTO cancellations(booking_id,cancelled_by,reason,fee_amount,cancelled_at,assignment_generation,waiver_reason)
            VALUES (?,?,?,?,?,?,?) RETURNING id
            """,Long.class,b.id(),actor,reason,fee,at(now),generation,waiver);
    }
    public boolean searchExpired(long id,Instant now){
        if(!enabled())return false;
        if(scheduledPolicy!=null&&scheduledPolicy.enabled()&&Boolean.TRUE.equals(jdbc.queryForObject(
                "SELECT EXISTS(SELECT 1 FROM bookings WHERE id=? AND booking_type='SCHEDULED')",Boolean.class,id)))return false;
        return Boolean.TRUE.equals(jdbc.queryForObject("SELECT active_search_millis+CASE WHEN search_started_at IS NULL THEN 0 ELSE greatest(0,floor(extract(epoch FROM (?::timestamptz-search_started_at))*1000)) END>=? FROM bookings WHERE id=?",Boolean.class,at(now),policy.lifecycle().maxSearchDuration().toMillis(),id));
    }
    @Transactional public void recoverExpiredSearches(){
        if(!enabled())return;Instant now=clock.instant();
        boolean scheduledEnabled=scheduledPolicy!=null&&scheduledPolicy.enabled();
        var ids=jdbc.queryForList("SELECT id FROM bookings WHERE status='SEARCHING' AND (?=false OR booking_type<>'SCHEDULED') AND active_search_millis+CASE WHEN search_started_at IS NULL THEN 0 ELSE greatest(0,floor(extract(epoch FROM (?::timestamptz-search_started_at))*1000)) END>=? ORDER BY id LIMIT 50",Long.class,scheduledEnabled,at(now),policy.lifecycle().maxSearchDuration().toMillis());
        for(long id:ids){var b=bookings.find(id,true);if(b.status().equals("SEARCHING"))exhaustSearchIfDue(b,now);}
    }
    public void requireArrivalEvidence(long helper,long booking,Instant now){
        var state=presence.read(helper,now);var location=state.location();
        Duration futureSkew=mobileProperties==null?HelperLocationFreshness.DEFAULT_FUTURE_SKEW:mobileProperties.locationFutureSkew();
        if(!state.online()||!HelperLocationFreshness.isFresh(location,now,policy.lifecycle().maxLocationAge(),futureSkew)
            ||location.accuracyMeters()>policy.lifecycle().maxAccuracyMeters())
            throw conflict("ARRIVAL_LOCATION_REQUIRED","Recent online device location with acceptable accuracy is required");
        if(!Boolean.TRUE.equals(jdbc.queryForObject("SELECT ST_DWithin(service_location,ST_SetSRID(ST_MakePoint(?,?),4326)::geography,?) FROM bookings WHERE id=?",Boolean.class,
                location.longitude(),location.latitude(),policy.lifecycle().arrivalRadiusMeters(),booking)))
            throw conflict("OUTSIDE_ARRIVAL_RADIUS","The Helper is outside the approved arrival radius");
    }
    public void beginSearch(long id,Instant now){if(enabled())jdbc.update("UPDATE bookings SET search_started_at=COALESCE(search_started_at,?) WHERE id=? AND status='SEARCHING'",at(now),id);}
    public void stopSearch(long id,Instant now){if(enabled())jdbc.update("UPDATE bookings SET active_search_millis=active_search_millis+CASE WHEN search_started_at IS NULL THEN 0 ELSE greatest(0,floor(extract(epoch FROM (?::timestamptz-search_started_at))*1000))::bigint END,search_started_at=NULL WHERE id=?",at(now),id);}
    public boolean exhaustSearchIfDue(Booking b,Instant now){
        if(!enabled()||!searchExpired(b.id(),now))return false;
        cleanup.apply(b.id(),now);stopSearch(b.id(),now);bookings.transition(b.id(),"SEARCHING","NO_HELPER",now);
        bookings.event(b.id(),b.customerId(),"booking.no_helper",now);events.emit(b.id(),b.customerId(),"booking.no_helper",now);return true;
    }
    private CancellationResult result(Booking b,BigDecimal fee,String waiver){return new CancellationResult(b.id(),b.id(),b.status(),generation(b.id()),fee,waiver,b.status().equals("SEARCHING"));}
    private Instant timestamp(Object value){return value==null?null:((java.sql.Timestamp)value).toInstant();}
    private ApiException missing(){return new ApiException(HttpStatus.NOT_FOUND,"BOOKING_NOT_FOUND","Booking is unavailable");}
    private ApiException conflict(String code,String message){return new ApiException(HttpStatus.CONFLICT,code,message);}
}
