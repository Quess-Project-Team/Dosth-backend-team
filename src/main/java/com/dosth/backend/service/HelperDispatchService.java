package com.dosth.backend.service;

import com.dosth.backend.common.exception.ApiException;
import com.dosth.backend.config.HelperWorkflowProperties;
import com.dosth.backend.dto.HelperWorkflowDtos.*;
import com.dosth.backend.repository.HelperBookingRepository;
import com.dosth.backend.dynamic.DirectBookingEligibility;
import java.time.*;
import java.util.*;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import static com.dosth.backend.repository.HelperBookingRepository.*;

@Service
@ConditionalOnProperty(name="helper.workflows.enabled",havingValue="true")
public class HelperDispatchService {
    private final JdbcTemplate jdbc;private final HelperBookingRepository bookings;private final HelperNearbyService nearby;
    private final HelperSchedulingService schedules;private final HelperMobileActor actors;private final HelperEligibilityService eligibility;
    private final HelperMobilePresenceStore presence;private final HelperWorkflowEvents events;private final HelperWorkflowProperties policy;private final Clock clock;
    private final HelperBookingReadSupport read;
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    private HelperDispatchDiagnostics diagnostics;
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    private com.dosth.backend.config.HelperMobileProperties mobileProperties;
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    private HelperFanoutService fanout;
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    private BookingAssignmentLifecycle lifecycle;
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    private DirectBookingEligibility directEligibility;
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    private HelperAcceptanceRateService acceptanceRate;
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    private com.dosth.backend.config.ScheduledFulfilmentProperties scheduledPolicy;
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    private ScheduledAdvanceDiscoveryService scheduledAdvance;
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    private ScheduledCapacityAdmissionService scheduledCapacity;
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    private ScheduledFulfilmentLifecycleService scheduledLifecycle;
    public HelperDispatchService(JdbcTemplate jdbc,HelperBookingRepository bookings,HelperNearbyService nearby,HelperSchedulingService schedules,
            HelperMobileActor actors,HelperEligibilityService eligibility,HelperMobilePresenceStore presence,HelperWorkflowEvents events,
            HelperWorkflowProperties policy,@Qualifier("helperMobileClock") Clock clock,HelperBookingReadSupport read){this.jdbc=jdbc;this.bookings=bookings;this.nearby=nearby;this.schedules=schedules;this.actors=actors;this.eligibility=eligibility;this.presence=presence;this.events=events;this.policy=policy;this.clock=clock;this.read=read;}
    @Transactional public Page<Offer> offers(Authentication auth,int page,int size){
        return offers(auth,page,size,false);
    }
    @Transactional public Page<Offer> offers(Authentication auth,int page,int size,boolean actionableOnly){
        long helper=actors.requireOperationalHelper(auth,false);if(page<0||size<1||size>100)throw new ApiException(HttpStatus.BAD_REQUEST,"INVALID_QUERY","Invalid pagination");
        String from=" FROM helper_job_offers o JOIN bookings b ON b.id=o.booking_id JOIN categories c ON c.id=b.category_id WHERE o.helper_id=?";
        if(fanout!=null&&fanout.enabled())from+=" AND (o.status<>'PENDING' OR EXISTS(SELECT 1 FROM helper_dispatch_attempts a WHERE a.id=o.attempt_id AND a.fanout_complete))";
        if(lifecycle!=null&&lifecycle.enabled())from+=" AND (o.status<>'PENDING' OR o.assignment_generation=b.assignment_generation)";
        else if(scheduledPolicy!=null&&scheduledPolicy.enabled())from+=" AND (o.status<>'PENDING' OR b.booking_type<>'SCHEDULED' OR o.assignment_generation=b.assignment_generation)";
        if(actionableOnly)from+=" AND o.status='PENDING' AND o.expires_at>now() AND b.status='SEARCHING' AND o.assignment_generation=b.assignment_generation";
        long total=jdbc.queryForObject("SELECT count(*)"+from,Long.class,helper);
        Instant now=clock.instant();
        var result=jdbc.query("""
            SELECT o.id,o.booking_id,CASE WHEN o.status='PENDING' AND o.expires_at<=? THEN 'EXPIRED' ELSE o.status END,
            o.created_at,o.expires_at,c.name,b.estimated_hours,b.estimate_amount,b.booking_type::text,b.scheduled_at,b.assignment_mode::text
            """+from+" ORDER BY CASE WHEN o.status='PENDING' AND o.expires_at>now() AND b.status='SEARCHING' THEN 0 ELSE 1 END,o.created_at DESC,o.id DESC LIMIT ? OFFSET ?",(r,n)->{
                long booking=r.getLong(2);Instant expiry=r.getObject(5,OffsetDateTime.class).toInstant();var scheduled=r.getObject(10,OffsetDateTime.class);
                // Keep exact Customer coordinates private before assignment while location policy is pending.
                return new Offer(r.getLong(1),booking,r.getString(3),r.getObject(4,OffsetDateTime.class).toInstant(),expiry,r.getString(6),r.getBigDecimal(7),r.getBigDecimal(8),null,null,
                    r.getString(9),scheduled==null?null:scheduled.toInstant(),read.tasks(booking),read.estimate(booking),"RESTRICTED_BEFORE_ASSIGNMENT",now,
                    Math.max(0,Duration.between(now,expiry).toSeconds()),"SCHEDULED".equals(r.getString(9)),r.getString(11));
            },at(now),helper,size,(long)page*size);
        return new Page<>(result,page,size,total);
    }
    @Transactional public void request(long bookingId){
        Booking b=bookings.find(bookingId,true);if(!b.status().equals("SEARCHING"))return;
        if(Boolean.TRUE.equals(jdbc.queryForObject("""
            SELECT EXISTS(SELECT 1 FROM helper_dispatch_attempts WHERE booking_id=? AND status='OPEN')
            OR EXISTS(SELECT 1 FROM outbox WHERE aggregate_type='HELPER_MOBILE' AND aggregate_id=?
                AND event_type='dispatch.work' AND helper_consumed_at IS NULL AND status IN ('PENDING','PUBLISHED'))
            """,Boolean.class,b.id(),b.id())))return;
        Instant now=clock.instant();
        if(isScheduledEngine(b)){
            events.emit(b.id(),null,"dispatch.work",now,b.assignmentGeneration());
            return;
        }
        Instant due=b.scheduledAt()==null?now:b.scheduledAt().minus(policy.scheduledLeadTime());
        events.emit(b.id(),null,"dispatch.work",due.isAfter(now)?due:now);
        org.slf4j.LoggerFactory.getLogger(getClass()).info("dispatch_initialized booking={} scheduled={} due={}",b.id(),b.scheduledAt()!=null,due.isAfter(now)?due:now);
    }
    @Transactional public void dispatch(long bookingId){
        Booking snapshot=bookings.find(bookingId,false);
        if(!snapshot.status().equals("SEARCHING"))return;
        if(isScheduledEngine(snapshot)){
            if(isDirect(bookingId)){dispatchDirect(snapshot);return;}
            if(scheduledAdvance!=null){scheduledAdvance.discover(bookingId);return;}
        }
        Instant discoveryTime=clock.instant();
        if(snapshot.scheduledAt()!=null&&snapshot.scheduledAt().minus(policy.scheduledLeadTime()).isAfter(discoveryTime)){
            events.emit(snapshot.id(),null,"dispatch.work",snapshot.scheduledAt().minus(policy.scheduledLeadTime()));return;
        }
        if(isDirect(bookingId)){dispatchDirect(snapshot);return;}
        if(fanout!=null&&fanout.enabled()){
            fanout.start(bookingId);return;
        }
        int discoveryAttempt=nextAttempt(snapshot.id());
        if(diagnostics!=null)diagnostics.prefilter(jdbc,snapshot.categoryId(),discoveryTime.minus(mobileProperties.locationMaxAge()));
        var previouslyOffered=new HashSet<>(jdbc.query("SELECT helper_id FROM helper_job_offers WHERE booking_id=?",(r,n)->r.getLong(1),snapshot.id()));
        // Acquire Helper eligibility locks before the booking lock, matching acceptance's lock order.
        // Recheck authoritative booking/attempt state after locking; matching is only advisory.
        var matches=discoveryAttempt>policy.maxAttempts()?List.<HelperNearbyService.Candidate>of():
            nearby.search(snapshot.categoryId(),snapshot.latitude(),snapshot.longitude(),
                Math.min(100_000,policy.radiusMeters()*Math.pow(policy.radiusExpansion(),discoveryAttempt-1)),
                policy.batchSize(),previouslyOffered,ids->schedules.available(ids,snapshot,discoveryTime));
        Booking b=bookings.find(bookingId,true);if(!b.status().equals("SEARCHING"))return;
        Instant now=clock.instant();if(b.scheduledAt()!=null&&b.scheduledAt().minus(policy.scheduledLeadTime()).isAfter(now)){events.emit(b.id(),null,"dispatch.work",b.scheduledAt().minus(policy.scheduledLeadTime()));return;}
        if(Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS(SELECT 1 FROM helper_dispatch_attempts WHERE booking_id=? AND status='OPEN')",Boolean.class,b.id())))return;
        int number=nextAttempt(b.id());
        if(number>policy.maxAttempts()){exhaust(b,now);return;}
        // Another dispatcher/timeout may have advanced policy while discovery waited for the booking lock.
        if(number!=discoveryAttempt){events.emit(b.id(),null,"dispatch.work",now);return;}
        double radius=policy.radiusMeters()*Math.pow(policy.radiusExpansion(),number-1);
        var excluded=new HashSet<>(jdbc.query("SELECT helper_id FROM helper_job_offers WHERE booking_id=?",(r,n)->r.getLong(1),b.id()));
        var candidates=matches.stream().filter(c->c.distanceMeters()<=radius&&!excluded.contains(c.helperId()))
            .filter(c->schedules.available(c.helperId(),b,now)).limit(policy.batchSize()).toList();
        Instant expires=now.plus(policy.offerTimeout());
        long attempt=jdbc.queryForObject("INSERT INTO helper_dispatch_attempts(booking_id,attempt_number,radius_meters,status,expires_at) VALUES (?,?,?,'OPEN',?) RETURNING id",Long.class,b.id(),number,radius,at(expires));
        for(var c:candidates){
            jdbc.update("INSERT INTO helper_job_offers(attempt_id,booking_id,helper_id,status,created_at,expires_at) VALUES (?,?,?,'PENDING',?,?)",attempt,b.id(),c.helperId(),at(now),at(expires));
            events.emit(b.id(),c.helperId(),"dispatch.request",now);
        }
        events.emit(b.id(),null,"dispatch.timeout",candidates.isEmpty()?now:expires);
    }
    @Transactional public void timeout(long bookingId){
        boolean direct=isDirect(bookingId);
        if(!direct&&scheduledPolicy!=null&&scheduledPolicy.enabled()&&scheduledAdvance!=null&&Boolean.TRUE.equals(jdbc.queryForObject(
                "SELECT EXISTS(SELECT 1 FROM bookings WHERE id=? AND booking_type='SCHEDULED')",Boolean.class,bookingId))){
            scheduledAdvance.timeout(bookingId);return;
        }
        if(acceptanceRate!=null){
            // Lock candidate helper profiles before bookings to match accept/reject lock ordering.
            var pendingHelpers=jdbc.queryForList("SELECT DISTINCT helper_id FROM helper_job_offers WHERE booking_id=? AND status='PENDING' ORDER BY helper_id",Long.class,bookingId);
            for(long helperId:pendingHelpers)jdbc.query("SELECT user_id FROM helper_profiles WHERE user_id=? FOR UPDATE",(r,n)->r.getLong(1),helperId);
        }
        Booking b=bookings.find(bookingId,true);if(!b.status().equals("SEARCHING"))return;Instant now=clock.instant();
        if(fanout!=null&&fanout.preparing(bookingId))return;
        int expired;
        List<Long> expiredHelpers;
        if(isScheduledEngine(b)){
            expired=jdbc.update("UPDATE helper_dispatch_attempts SET status='EXPIRED' WHERE booking_id=? AND assignment_generation=? AND status='OPEN' AND (expires_at<=? OR NOT EXISTS(SELECT 1 FROM helper_job_offers o WHERE o.attempt_id=helper_dispatch_attempts.id AND o.status='PENDING' AND o.expires_at>?))",b.id(),b.assignmentGeneration(),at(now),at(now));
            if(expired==0)return;
            expiredHelpers=jdbc.queryForList("UPDATE helper_job_offers SET status='EXPIRED',responded_at=? WHERE booking_id=? AND assignment_generation=? AND status='PENDING' RETURNING helper_id",Long.class,at(now),b.id(),b.assignmentGeneration());
        }else{
            expired=jdbc.update("UPDATE helper_dispatch_attempts SET status='EXPIRED' WHERE booking_id=? AND status='OPEN' AND (expires_at<=? OR NOT EXISTS(SELECT 1 FROM helper_job_offers o WHERE o.attempt_id=helper_dispatch_attempts.id AND o.status='PENDING' AND o.expires_at>?))",b.id(),at(now),at(now));
            if(expired==0)return;
            expiredHelpers=jdbc.queryForList("UPDATE helper_job_offers SET status='EXPIRED',responded_at=? WHERE booking_id=? AND status='PENDING' RETURNING helper_id",Long.class,at(now),b.id());
        }
        if(acceptanceRate!=null&&!expiredHelpers.isEmpty())acceptanceRate.recalculateAll(expiredHelpers);
        if(direct){exhaust(b,now);return;}
        events.emit(b.id(),null,"dispatch.work",now);
    }
    @Transactional public Booking accept(Authentication auth,long bookingId){
        long helper=actors.requireOperationalHelper(auth,true);
        requireOffered(helper,bookingId);
        Booking b=bookings.find(bookingId,true);Instant now=clock.instant();
        boolean direct=isDirect(bookingId);
        if(direct){
            Long selected=jdbc.queryForObject("SELECT selected_helper_id FROM bookings WHERE id=?",Long.class,bookingId);
            if(selected==null||selected!=helper)throw new ApiException(HttpStatus.NOT_FOUND,"JOB_OFFER_NOT_FOUND","Job offer is unavailable");
        }
        if(Objects.equals(b.helperId(),helper)&&!Set.of("SEARCHING","CANCELLED").contains(b.status())&&Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS(SELECT 1 FROM helper_job_offers WHERE booking_id=? AND helper_id=? AND status='ACCEPTED')",Boolean.class,b.id(),helper)))return b;
        if(!b.status().equals("SEARCHING")||b.helperId()!=null)throw new ApiException(HttpStatus.CONFLICT,"BOOKING_ALREADY_ASSIGNED","The offered booking is no longer available for assignment");
        boolean scheduledEngine=isScheduledEngine(b);
        if(scheduledEngine&&!b.scheduledAt().isAfter(now))
            throw new ApiException(HttpStatus.CONFLICT,"SCHEDULED_ASSIGNMENT_DEADLINE_PASSED","Scheduled assignment must be accepted before service start");
        if(direct)requireDirectTaskEligible(helper,b,now);
        if(!scheduledEngine&&lifecycle!=null&&lifecycle.enabled()&&lifecycle.searchExpired(bookingId,now))throw new ApiException(HttpStatus.CONFLICT,"SEARCH_BUDGET_EXHAUSTED","The booking search window has ended");
        if(fanout!=null&&fanout.preparing(bookingId))throw new ApiException(HttpStatus.CONFLICT,"DISPATCH_ROUND_PREPARING","The dispatch round is still preparing offers; reconcile and retry");
        if(!eligibility.check(helper).eligible())
            throw new ApiException(HttpStatus.FORBIDDEN,"HELPER_NOT_ELIGIBLE","An approved Helper meeting current account and KYC requirements is required");
        if(scheduledEngine&&!direct){
            if(scheduledAdvance==null||!scheduledAdvance.eligible(helper,b,now))
                throw new ApiException(HttpStatus.CONFLICT,"SCHEDULED_HELPER_INELIGIBLE","Declared service area, availability or reservation no longer permits this future booking");
        }else if(!scheduledEngine){
            var current=presence.read(helper,now);
            if(!current.online()||!HelperLocationFreshness.isFresh(current.location(),now,mobileProperties))
                throw new ApiException(HttpStatus.FORBIDDEN,"HELPER_NOT_ELIGIBLE","An online approved Helper with a fresh location is required");
        }
        if(!Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS(SELECT 1 FROM helper_categories hc JOIN categories c ON c.id=hc.category_id WHERE helper_id=? AND category_id=? AND c.active)",Boolean.class,helper,b.categoryId())))throw conflict();
        var offered=ownOffer(helper,b.id());
        if((lifecycle!=null&&lifecycle.enabled()||scheduledEngine)&&!Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS(SELECT 1 FROM helper_job_offers WHERE id=? AND assignment_generation=?)",Boolean.class,offered.id(),b.assignmentGeneration())))throw offerUnavailable(offered,now);
        if(fanout!=null&&fanout.enabled()&&!Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS(SELECT 1 FROM helper_job_offers o JOIN helper_dispatch_attempts a ON a.id=o.attempt_id WHERE o.id=? AND a.status='OPEN' AND a.fanout_complete)",Boolean.class,offered.id())))throw offerUnavailable(offered,now);
        if(!offered.status().equals("PENDING")||!offered.expiresAt().isAfter(now))throw offerUnavailable(offered,now);
        Long offer=offered.id();
        schedules.reserve(helper,b,now);
        int won=jdbc.update("UPDATE bookings SET helper_id=?,status='ASSIGNED',assigned_at=?,updated_at=? WHERE id=? AND status='SEARCHING' AND helper_id IS NULL",helper,at(now),at(now),b.id());if(won!=1)throw conflict();
        if(scheduledEngine&&scheduledCapacity!=null)scheduledCapacity.convertToAssignment(b.id(),helper,now);
        if(lifecycle!=null&&lifecycle.enabled()){
            lifecycle.stopSearch(b.id(),now);
            jdbc.update("""
                INSERT INTO booking_assignment_history(booking_id,assignment_generation,helper_id,assigned_at,status,occupied_start,occupied_end)
                SELECT b.id,b.assignment_generation,b.helper_id,b.assigned_at,'ASSIGNED',r.occupied_start,r.occupied_end
                FROM bookings b JOIN helper_booking_reservations r ON r.booking_id=b.id WHERE b.id=? ON CONFLICT DO NOTHING
                """,b.id());
        }
        int accepted=jdbc.update("UPDATE helper_job_offers SET status='ACCEPTED',responded_at=? WHERE id=?",at(now),offer);
        if(accepted>0&&acceptanceRate!=null)acceptanceRate.recalculate(helper);
        withdraw(b.id(),helper,now);
        jdbc.update("UPDATE helper_dispatch_attempts SET status='ASSIGNED' WHERE booking_id=? AND status='OPEN'",b.id());
        bookings.event(b.id(),helper,"booking.assigned",now);
        events.emit(b.id(),helper,"booking.assigned",now);
        events.emit(b.id(),b.customerId(),"booking.assigned",now);
        if(scheduledEngine){
            bookings.event(b.id(),helper,"booking.scheduled_helper_committed",now);
            events.emit(b.id(),helper,"booking.scheduled_helper_committed",now,b.assignmentGeneration());
            events.emit(b.id(),b.customerId(),"booking.scheduled_helper_committed",now,b.assignmentGeneration());
            if(scheduledLifecycle!=null)scheduledLifecycle.assigned(b,helper,now);
        }
        return bookings.find(b.id(),false);
    }
    @Transactional public OfferDecision reject(Authentication auth,long bookingId){
        long helper=actors.requireOperationalHelper(auth,true);requireOffered(helper,bookingId);Booking b=bookings.find(bookingId,true);Instant now=clock.instant();
        var offered=ownOffer(helper,b.id());
        if(isScheduledEngine(b)&&!Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS(SELECT 1 FROM helper_job_offers WHERE id=? AND assignment_generation=?)",Boolean.class,offered.id(),b.assignmentGeneration())))throw offerUnavailable(offered,now);
        if(offered.status().equals("REJECTED"))return new OfferDecision(b.id(),"REJECTED",offered.respondedAt(),now);
        if(!b.status().equals("SEARCHING")||!offered.status().equals("PENDING")||!offered.expiresAt().isAfter(now))throw offerUnavailable(offered,now);
        int changed=jdbc.update("UPDATE helper_job_offers SET status='REJECTED',responded_at=? WHERE booking_id=? AND helper_id=? AND status='PENDING' AND expires_at>?",at(now),b.id(),helper,at(now));
        if(changed==0&&!Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS(SELECT 1 FROM helper_job_offers WHERE booking_id=? AND helper_id=? AND status='REJECTED')",Boolean.class,b.id(),helper)))throw conflict();
        if(changed>0&&acceptanceRate!=null)acceptanceRate.recalculate(helper);
        events.emit(b.id(),null,"dispatch.timeout",now);
        return new OfferDecision(b.id(),"REJECTED",ownOffer(helper,b.id()).respondedAt(),now);
    }
    private record OwnedOffer(long id,String status,Instant expiresAt,Instant respondedAt){}
    private int nextAttempt(long booking){return jdbc.queryForObject("SELECT COALESCE(max(attempt_number),0)+1 FROM helper_dispatch_attempts WHERE booking_id=?",Integer.class,booking);}
    private boolean isDirect(long booking){return Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS(SELECT 1 FROM bookings WHERE id=? AND assignment_mode='DIRECT')",Boolean.class,booking));}
    private boolean isScheduledEngine(Booking b){return b!=null&&b.scheduledAt()!=null&&scheduledPolicy!=null&&scheduledPolicy.enabled();}
    private void dispatchDirect(Booking b){
        Instant now=clock.instant();
        if(b.scheduledAt()!=null&&!isScheduledEngine(b))
            throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE,"SCHEDULED_FULFILMENT_NOT_ENABLED","Scheduled fulfilment is not active");
        var rows=jdbc.queryForList("SELECT selected_helper_id FROM bookings WHERE id=? AND assignment_mode='DIRECT'",b.id());
        if(rows.isEmpty()||rows.getFirst().get("selected_helper_id")==null){exhaust(b,now);return;}
        long selected=((Number)rows.getFirst().get("selected_helper_id")).longValue();
        try{requireDirectTaskEligible(selected,b,now);}
        catch(ApiException e){if(e.getStatus()==HttpStatus.SERVICE_UNAVAILABLE)throw e;exhaust(b,now);return;}
        Booking current=bookings.find(b.id(),true);if(!current.status().equals("SEARCHING"))return;
        boolean scheduled=isScheduledEngine(current);
        int generation=current.assignmentGeneration();
        if(scheduled){
            if(Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS(SELECT 1 FROM helper_dispatch_attempts WHERE booking_id=? AND assignment_generation=? AND status='OPEN')",Boolean.class,current.id(),generation)))return;
            if(Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS(SELECT 1 FROM helper_dispatch_attempts WHERE booking_id=? AND assignment_generation=?)",Boolean.class,current.id(),generation))){exhaust(current,now);return;}
            Instant expires=now.plus(scheduledPolicy.offerExpiration());
            if(current.scheduledAt()!=null&&current.scheduledAt().isBefore(expires))expires=current.scheduledAt();
            if(!expires.isAfter(now)){exhaust(current,now);return;}
            long attempt=jdbc.queryForObject("""
                INSERT INTO helper_dispatch_attempts(booking_id,assignment_generation,attempt_number,radius_meters,status,expires_at,fanout_complete,notification_complete)
                VALUES (?,?,1,?,'OPEN',?,true,true) RETURNING id
                """,Long.class,current.id(),generation,policy.radiusMeters(),at(expires));
            jdbc.update("INSERT INTO helper_job_offers(attempt_id,booking_id,helper_id,status,created_at,expires_at,assignment_generation) VALUES (?,?,?,'PENDING',?,?,?)",
                    attempt,current.id(),selected,at(now),at(expires),generation);
            events.emit(current.id(),selected,"dispatch.request",now,generation);
            events.emit(current.id(),null,"dispatch.timeout",expires,generation);
            return;
        }
        if(Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS(SELECT 1 FROM helper_dispatch_attempts WHERE booking_id=? AND status='OPEN')",Boolean.class,b.id())))return;
        if(Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS(SELECT 1 FROM helper_dispatch_attempts WHERE booking_id=?)",Boolean.class,b.id()))){exhaust(b,now);return;}
        Instant expires=now.plus(policy.offerTimeout());
        long attempt=jdbc.queryForObject("""
            INSERT INTO helper_dispatch_attempts(booking_id,attempt_number,radius_meters,status,expires_at,fanout_complete,notification_complete)
            VALUES (?,1,?,'OPEN',?,true,true) RETURNING id
            """,Long.class,b.id(),policy.radiusMeters(),at(expires));
        jdbc.update("INSERT INTO helper_job_offers(attempt_id,booking_id,helper_id,status,created_at,expires_at) VALUES (?,?,?,'PENDING',?,?)",
                attempt,b.id(),selected,at(now),at(expires));
        events.emit(b.id(),selected,"dispatch.request",now);
        events.emit(b.id(),null,"dispatch.timeout",expires);
    }
    private void requireDirectTaskEligible(long helper,Booking b,Instant now){
        if(directEligibility==null)throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE,"DIRECT_DISPATCH_UNAVAILABLE","Direct assignment validation is unavailable");
        var task=jdbc.queryForList("""
            SELECT t.id AS task_id,r.configuration_id AS configuration_id
            FROM booking_items bi JOIN tasks t ON t.id=bi.task_id
            LEFT JOIN service_configurations sc ON sc.task_id=t.id AND sc.active
            LEFT JOIN service_configuration_revisions r ON r.id=sc.published_revision_id
                AND r.configuration_id=sc.id AND r.state='PUBLISHED'
                AND (r.effective_from IS NULL OR r.effective_from<=?::timestamptz)
                AND (r.effective_until IS NULL OR r.effective_until>?::timestamptz)
            WHERE bi.booking_id=? AND t.category_id=? ORDER BY bi.id LIMIT 1
            """,now.toString(),now.toString(),b.id(),b.categoryId());
        if(task.isEmpty())throw new ApiException(HttpStatus.CONFLICT,"DIRECT_TASK_NOT_ELIGIBLE","The booked task is no longer available");
        Object rawConfigId=task.getFirst().get("configuration_id");
        Long configurationId=rawConfigId==null?null:((Number)rawConfigId).longValue();
        long taskId=((Number)task.getFirst().get("task_id")).longValue();
        if(b.scheduledAt()!=null){
            directEligibility.requireScheduledEligible(helper,b.categoryId(),taskId,configurationId,
                    java.math.BigDecimal.valueOf(b.latitude()),java.math.BigDecimal.valueOf(b.longitude()),
                    b.estimatedHours(),b.scheduledAt(),now);
        }else{
            directEligibility.requireEligible(helper,b.categoryId(),taskId,configurationId,
                    java.math.BigDecimal.valueOf(b.latitude()),java.math.BigDecimal.valueOf(b.longitude()),
                    b.estimatedHours(),now);
        }
    }
    private void requireOffered(long helper,long booking){
        if(!Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS(SELECT 1 FROM helper_job_offers WHERE helper_id=? AND booking_id=?)",Boolean.class,helper,booking)))
            throw new ApiException(HttpStatus.NOT_FOUND,"JOB_OFFER_NOT_FOUND","Job offer is unavailable");
    }
    private OwnedOffer ownOffer(long helper,long booking){return jdbc.query("SELECT id,status,expires_at,responded_at FROM helper_job_offers WHERE helper_id=? AND booking_id=? ORDER BY id DESC LIMIT 1 FOR UPDATE",(r,n)->{
        var responded=r.getObject(4,OffsetDateTime.class);return new OwnedOffer(r.getLong(1),r.getString(2),r.getObject(3,OffsetDateTime.class).toInstant(),responded==null?null:responded.toInstant());
    },helper,booking).getFirst();}
    private ApiException offerUnavailable(OwnedOffer offer,Instant now){return new ApiException(HttpStatus.CONFLICT,
        offer.status().equals("EXPIRED")||offer.status().equals("PENDING")&&!offer.expiresAt().isAfter(now)?"JOB_OFFER_EXPIRED":"JOB_OFFER_UNAVAILABLE","Job offer is no longer actionable");}
    public void withdraw(long booking,Long winner,Instant now){
        events.withdrawOffers(booking,winner,now);
    }
    private void exhaust(Booking b,Instant now){
        bookings.transition(b.id(),"SEARCHING","NO_HELPER",now);
        if(scheduledPolicy!=null&&scheduledPolicy.enabled()&&"SCHEDULED".equals(b.bookingType())){
            jdbc.update("UPDATE scheduled_capacity_holds SET status='RELEASED',updated_at=? WHERE booking_id=? AND status<>'RELEASED'",at(now),b.id());
            jdbc.update("INSERT INTO booking_events(booking_id,event_type,occurred_at,assignment_generation) VALUES (?,'booking.no_helper',?,?)",b.id(),at(now),b.assignmentGeneration());
            events.emit(b.id(),b.customerId(),"booking.no_helper",now,b.assignmentGeneration());
            return;
        }
        jdbc.update("INSERT INTO booking_events(booking_id,event_type,occurred_at) VALUES (?,'booking.no_helper',?)",b.id(),at(now));
        events.emit(b.id(),b.customerId(),"booking.no_helper",now);
    }
}
