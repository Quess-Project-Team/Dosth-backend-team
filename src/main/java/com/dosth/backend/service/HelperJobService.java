package com.dosth.backend.service;

import com.dosth.backend.common.exception.ApiException;
import com.dosth.backend.config.HelperWorkflowProperties;
import com.dosth.backend.dto.HelperWorkflowDtos.*;
import com.dosth.backend.repository.HelperBookingRepository;
import java.security.SecureRandom;
import java.time.*;
import java.util.*;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import static com.dosth.backend.repository.HelperBookingRepository.*;

@Service
@ConditionalOnProperty(name="helper.workflows.enabled",havingValue="true")
public class HelperJobService {
    private final JdbcTemplate jdbc;
    private final HelperBookingRepository bookings;
    private final HelperWorkflowActor actors;
    private final HelperWorkflowEvents events;
    private final HelperDispatchService dispatch;
    private final HelperWorkflowProperties policy;
    private final PasswordEncoder passwords;
    private final Clock clock;
    private final HelperJobOtpGuard otpGuard;
    private final HelperJobOtpVault otpVault;
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    private BookingCancellationCleanup cancellationCleanup;
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    private BookingAssignmentLifecycle lifecycle;
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    private ScheduledReplacementService scheduledReplacement;
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    private ScheduledAvailabilityProtection scheduledProtection;
    private final BillService bills;
    private final org.springframework.beans.factory.ObjectProvider<HelperJobOtpDelivery> otpDelivery;
    private final SecureRandom random=new SecureRandom();
    private static final String ARRIVAL_PAYLOAD="{\"arrival_mode\":\"HELPER_SELF_DECLARED\",\"gps_verified\":false}";
    public HelperJobService(JdbcTemplate jdbc,HelperBookingRepository bookings,HelperWorkflowActor actors,
            HelperWorkflowEvents events,HelperDispatchService dispatch,HelperWorkflowProperties policy,
            PasswordEncoder passwords,@Qualifier("helperMobileClock") Clock clock,HelperJobOtpGuard otpGuard,
            org.springframework.beans.factory.ObjectProvider<HelperJobOtpDelivery> otpDelivery,BillService bills,HelperJobOtpVault otpVault){
        this.jdbc=jdbc;this.bookings=bookings;this.actors=actors;this.events=events;this.dispatch=dispatch;
        this.policy=policy;this.passwords=passwords;this.clock=clock;
        this.otpGuard=otpGuard;this.otpDelivery=otpDelivery;
        this.bills=bills;
        this.otpVault=otpVault;
    }
    @Transactional public Booking details(Authentication auth,long id){return bookings.owned(actors.operationalParticipant(auth,false),id,false);}
    @Transactional public Page<Booking> list(Authentication auth,int page,int size,String state){return bookings.list(actors.operationalParticipant(auth,false),page,size,state);}
    @Transactional(isolation=org.springframework.transaction.annotation.Isolation.REPEATABLE_READ)
    public Page<Booking> list(Authentication auth,int page,int size,String state,String status,LocalDate from,LocalDate to,String zone){
        return bookings.list(actors.operationalParticipant(auth,false),page,size,state,status,HelperReportingRange.resolve(from,to,null,zone,clock));
    }
    @Transactional public Booking enRoute(Authentication auth,long id){
        var actor=helper(auth);var b=bookings.owned(actor,id,true);Instant now=clock.instant();
        if(b.status().equals("EN_ROUTE"))return b;
        if(!b.status().equals("ASSIGNED"))throw conflict();
        bookings.transition(id,"ASSIGNED","EN_ROUTE",now);record(b,actor.id(),"job.en_route",now);return bookings.find(id,false);
    }
    @Transactional public Booking arrived(Authentication auth,long id){
        var actor=helper(auth);var b=bookings.owned(actor,id,true);if(!b.status().equals("EN_ROUTE"))throw conflict();
        if(hasArrivalForCurrentGeneration(id))return b;
        Instant now=clock.instant();
        if(strictLifecycle()){
            int changed=jdbc.update("UPDATE bookings SET validated_arrived_at=?,arrived_generation=assignment_generation WHERE id=? AND status='EN_ROUTE' AND assignment_generation=?",at(now),id,b.assignmentGeneration());
            if(changed!=1)throw conflict();
        }
        record(b,actor.id(),"job.arrived",ARRIVAL_PAYLOAD,now);
        // Issuance is tied to this verified Helper-owned transition. The Customer-only read API remains the sole code disclosure path.
        boolean currentSession=strictLifecycle()
            ?Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS(SELECT 1 FROM job_sessions WHERE booking_id=? AND assignment_generation=?)",Boolean.class,id,b.assignmentGeneration()))
            :Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS(SELECT 1 FROM job_sessions WHERE booking_id=?)",Boolean.class,id));
        if(!currentSession)
            issue(new HelperWorkflowActor.Actor(b.customerId(),"CUSTOMER"),b,null,false,null);
        return bookings.find(id,false);
    }
    public record IssuedOtp(String code,Instant expiresAt){@Override public String toString(){return "IssuedOtp[REDACTED]";}}
    public record OtpDeliveryResult(String status,Instant expiresAt){}
    /** Shared Customer module calls this boundary after authenticating the owner; never expose codes to Helpers. */
    @Transactional public OtpDeliveryResult deliverStartOtp(Authentication customer,long id){
        var actor=actors.operationalParticipant(customer,false);if(!actor.role().equals("CUSTOMER"))throw HelperWorkflowActor.denied();
        bookings.owned(actor,id,true);
        var provider=otpDelivery.getIfAvailable();
        if(provider==null)throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE,"JOB_OTP_DELIVERY_UNCONFIGURED","Customer job code delivery is not configured");
        var issued=issueStartOtp(customer,id);
        try{provider.deliver(actor.id(),id,issued.code(),issued.expiresAt());}
        catch(RuntimeException failure){throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE,"JOB_OTP_DELIVERY_UNAVAILABLE","Customer job code delivery could not be accepted");}
        return new OtpDeliveryResult("PROVIDER_ACCEPTED",issued.expiresAt());
    }
    /** Compatibility: issue once on the first legacy GET; subsequent polling is read-only. */
    @Transactional public IssuedOtp getOrIssueStartOtp(Authentication customer,long id){
        var actor=actors.operationalParticipant(customer,false);
        if(!actor.role().equals("CUSTOMER"))throw HelperWorkflowActor.denied();
        var b=bookings.owned(actor,id,true);
        if(!b.status().equals("EN_ROUTE"))throw conflict();
        requireArrival(id);
        var sessions=jdbc.queryForList("SELECT start_otp_hash,otp_expires_at,otp_locked_at,otp_verified_at FROM job_sessions WHERE booking_id=?",id);
        if(sessions.isEmpty())return issueStartOtp(customer,id);
        if(lifecycle!=null&&lifecycle.enabled()&&jdbc.queryForObject("SELECT assignment_generation FROM job_sessions WHERE booking_id=?",Integer.class,id)!=b.assignmentGeneration())return issueStartOtp(customer,id);
        var session=sessions.getFirst();
        if(session.get("otp_locked_at")!=null||session.get("otp_verified_at")!=null||session.get("start_otp_hash")==null)throw conflict();
        Instant expiry=session.get("otp_expires_at")==null?Instant.EPOCH:((java.sql.Timestamp)session.get("otp_expires_at")).toInstant();
        if(!expiry.isAfter(clock.instant()))throw new ApiException(HttpStatus.CONFLICT,"JOB_OTP_EXPIRED","Explicitly regenerate the expired job code");
        String verifier=(String)session.get("start_otp_hash");String code=otpVault.read(id,verifier);
        if(!passwords.matches(id+":"+code,verifier))throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE,"JOB_OTP_DISPLAY_UNAVAILABLE","The active job code cannot be retrieved");
        return new IssuedOtp(code,expiry);
    }
    /** Explicit issuance/regeneration boundary; callers must authenticate the owning Customer. */
    @Transactional public IssuedOtp issueStartOtp(Authentication customer,long id){
        return issue(customer,id,false,null);
    }
    @Transactional public IssuedOtp regenerateStartOtp(Authentication customer,long id,Integer expectedGeneration){
        return issue(customer,id,true,expectedGeneration);
    }
    @Transactional public IssuedOtp confirmReadiness(Authentication customer,long id,Integer expectedGeneration){
        var actor=actors.operationalParticipant(customer,false);if(!actor.role().equals("CUSTOMER"))throw HelperWorkflowActor.denied();
        var b=bookings.owned(actor,id,true);
        if(strictLifecycle())requireExpectedGeneration(id,expectedGeneration);
        requireArrival(id);
        return issue(actor,b,customer,false,expectedGeneration);
    }
    private IssuedOtp issue(Authentication customer,long id,boolean regenerate,Integer expectedGeneration){
        var actor=actors.operationalParticipant(customer,false);if(!actor.role().equals("CUSTOMER"))throw HelperWorkflowActor.denied();
        var b=bookings.owned(actor,id,true);
        return issue(actor,b,customer,regenerate,expectedGeneration);
    }
    private IssuedOtp issue(HelperWorkflowActor.Actor actor,Booking b,Authentication customer,boolean regenerate,Integer expectedGeneration){
        long id=b.id();if(!actor.role().equals("CUSTOMER")||b.customerId()!=actor.id())throw HelperWorkflowActor.denied();
        if(!b.status().equals("EN_ROUTE"))throw conflict();
        requireArrival(id);
        if(strictLifecycle()){
            if(regenerate)requireExpectedGeneration(id,expectedGeneration);
        }
        // Rotating a code never resets the booking's attempt budget or unlocks a locked session.
        var locked=jdbc.queryForList("SELECT otp_locked_at,otp_verified_at FROM job_sessions WHERE booking_id=?",id);
        boolean newGeneration=lifecycle!=null&&lifecycle.enabled()&&!locked.isEmpty()
            &&jdbc.queryForObject("SELECT assignment_generation FROM job_sessions WHERE booking_id=?",Integer.class,id)!=b.assignmentGeneration();
        if(!newGeneration&&!locked.isEmpty()&&(locked.getFirst().get("otp_locked_at")!=null||locked.getFirst().get("otp_verified_at")!=null))throw conflict();
        Instant now=clock.instant();Instant window=now;int issuedCount=0;
        if(strictLifecycle()&&!newGeneration&&!locked.isEmpty()){
            if(!regenerate){
                if(customer==null)throw conflict();
                return getOrIssueStartOtp(customer,id);
            }
            var state=jdbc.queryForMap("SELECT otp_last_issued_at,otp_issue_window_started_at,otp_issue_count FROM job_sessions WHERE booking_id=?",id);
            Instant last=instant(state.get("otp_last_issued_at"));
            if(last!=null&&now.isBefore(last.plus(policy.otp().regenerationCooldown())))
                throw new ApiException(HttpStatus.TOO_MANY_REQUESTS,"JOB_OTP_REGENERATION_COOLDOWN","Wait before explicitly regenerating the code");
            Instant previousWindow=instant(state.get("otp_issue_window_started_at"));
            if(previousWindow!=null&&now.isBefore(previousWindow.plus(policy.otp().issuanceWindow()))){window=previousWindow;issuedCount=((Number)state.get("otp_issue_count")).intValue();}
            if(issuedCount>=policy.otp().maxIssuances())throw new ApiException(HttpStatus.TOO_MANY_REQUESTS,"JOB_OTP_ISSUANCE_LIMIT","The current issuance window is exhausted");
        }
        otpGuard.check(actor.id(),id,true,b.assignmentGeneration());
        String code=String.format(Locale.ROOT,"%06d",random.nextInt(1_000_000));
        Instant expiry=now.plus(strictLifecycle()?policy.otp().validity():otpGuard.ttl()).truncatedTo(java.time.temporal.ChronoUnit.MICROS);
        String verifier=passwords.encode(id+":"+code);
        // Unique verifier-bound cache keys preserve the old display copy on database rollback.
        // An orphaned encrypted copy is unreachable through committed session state and expires.
        otpVault.store(id,verifier,code,expiry);
        if(lifecycle!=null&&lifecycle.enabled())jdbc.update("""
            INSERT INTO job_sessions(booking_id,start_otp_hash,otp_expires_at,assignment_generation) VALUES (?,?,?,?)
            ON CONFLICT(booking_id) DO UPDATE SET start_otp_hash=excluded.start_otp_hash,otp_expires_at=excluded.otp_expires_at,
                otp_attempt_count=CASE WHEN job_sessions.assignment_generation<>excluded.assignment_generation THEN 0 ELSE job_sessions.otp_attempt_count END,
                otp_locked_at=CASE WHEN job_sessions.assignment_generation<>excluded.assignment_generation THEN NULL ELSE job_sessions.otp_locked_at END,
                assignment_generation=excluded.assignment_generation
            """,id,verifier,at(expiry),b.assignmentGeneration());
        else jdbc.update("""
            INSERT INTO job_sessions(booking_id,start_otp_hash,otp_expires_at) VALUES (?,?,?)
            ON CONFLICT(booking_id) DO UPDATE SET start_otp_hash=excluded.start_otp_hash,otp_expires_at=excluded.otp_expires_at
            """,id,verifier,at(expiry));
        if(strictLifecycle())jdbc.update("UPDATE job_sessions SET otp_last_issued_at=?,otp_issue_window_started_at=?,otp_issue_count=? WHERE booking_id=?",at(now),at(window),issuedCount+1,id);
        return new IssuedOtp(code,expiry);
    }
    public static class OtpRejected extends ApiException {
        public OtpRejected(){super(HttpStatus.CONFLICT,"JOB_OTP_REJECTED","Job code is invalid, expired, locked or already used");}
    }
    @Transactional(noRollbackFor=OtpRejected.class) public Booking start(Authentication auth,long id,String code){
        var actor=strictLifecycle()?actors.serviceStartHelper(auth):helper(auth);var b=bookings.owned(actor,id,true);Instant now=clock.instant();
        // A retry can recover the already-verified start; it cannot consume a code again or restart time.
        if(b.status().equals("STARTED")&&b.startedAt()!=null&&Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS(SELECT 1 FROM job_sessions WHERE booking_id=? AND otp_verified_at IS NOT NULL AND start_otp_hash IS NULL)",Boolean.class,id)))return b;
        if(!b.status().equals("EN_ROUTE")||!hasArrivalForCurrentGeneration(id))throw conflict();
        if(strictLifecycle())requireArrival(id);
        ScheduledServiceStartPolicy.requireAllowed(b.bookingType(),b.scheduledAt(),now);
        otpGuard.check(actor.id(),id,false,b.assignmentGeneration());
        var rows=jdbc.queryForList("SELECT * FROM job_sessions WHERE booking_id=? FOR UPDATE",id);
        if(rows.isEmpty())throw new OtpRejected();var s=rows.getFirst();
        if(lifecycle!=null&&lifecycle.enabled()&&((Number)s.get("assignment_generation")).intValue()!=b.assignmentGeneration())throw new OtpRejected();
        if(s.get("otp_locked_at")!=null||s.get("otp_verified_at")!=null||s.get("started_at")!=null)throw new OtpRejected();
        Instant expiry=s.get("otp_expires_at")==null?Instant.EPOCH:((java.sql.Timestamp)s.get("otp_expires_at")).toInstant();
        String hash=(String)s.get("start_otp_hash");
        if(!expiry.isAfter(now)||hash==null||code==null||!code.matches("[0-9]{6}")||!passwords.matches(id+":"+code,hash)){
            jdbc.update("UPDATE job_sessions SET otp_attempt_count=otp_attempt_count+1,otp_locked_at=CASE WHEN otp_attempt_count+1>=? THEN ? ELSE otp_locked_at END WHERE booking_id=?",policy.otpMaxAttempts(),at(now),id);
            throw new OtpRejected();
        }
        // Never allow an early estimated bill to become the authoritative completed bill.
        if(hasFinancialRecord(id))throw billingHold();
        if(Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS(SELECT 1 FROM bookings WHERE helper_id=? AND id<>? AND status='STARTED')",Boolean.class,actor.id(),id)))throw conflict();
        Instant serviceEnd=now.plusSeconds(b.estimatedHours().multiply(java.math.BigDecimal.valueOf(3600))
                .setScale(0,java.math.RoundingMode.CEILING).longValueExact());
        if(scheduledProtection!=null&&!scheduledProtection.available(actor.id(),id,now,serviceEnd))
            throw new ApiException(HttpStatus.CONFLICT,"SCHEDULE_CONFLICT","The actual service start would conflict with an upcoming scheduled booking");
        Instant reservedEnd=serviceEnd.plus(policy.travelBuffer());
        if(Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS(SELECT 1 FROM helper_booking_reservations WHERE helper_id=? AND booking_id<>? AND released_at IS NULL AND occupied_start<? AND occupied_end>?)",Boolean.class,actor.id(),id,at(reservedEnd),at(now))))throw conflict();
        jdbc.update("UPDATE helper_booking_reservations SET occupied_start=?,occupied_end=? WHERE booking_id=? AND released_at IS NULL",at(now),at(reservedEnd),id);
        jdbc.update("UPDATE job_sessions SET otp_verified_at=?,started_at=?,start_otp_hash=NULL WHERE booking_id=?",at(now),at(now),id);
        bookings.transition(id,"EN_ROUTE","STARTED",now);record(b,actor.id(),"job.started",now);return bookings.find(id,false);
    }
    @Transactional public Booking complete(Authentication auth,long id){
        var actor=helper(auth);var b=bookings.owned(actor,id,true);Instant now=clock.instant();
        if(Set.of("COMPLETED","PAID").contains(b.status())&&b.endedAt()!=null)return b;
        if(!b.status().equals("STARTED")||b.startedAt()==null||b.endedAt()!=null||now.isBefore(b.startedAt()))throw conflict();
        if(hasPayments(id))throw billingHold();
        long approved=jdbc.queryForObject("SELECT COALESCE(sum(additional_minutes),0) FROM helper_overtime_requests WHERE booking_id=? AND status='APPROVED'",Long.class,id);
        long allowed=b.estimatedHours().multiply(java.math.BigDecimal.valueOf(3600)).longValue()+approved*60;
        // Kuna's calculator currently bills all elapsed time. Fail closed until he supports an approved-overtime cap.
        if(Duration.between(b.startedAt(),now).getSeconds()>allowed)throw billingHold();
        jdbc.update("UPDATE job_sessions SET ended_at=? WHERE booking_id=? AND ended_at IS NULL",at(now),id);
        bookings.transition(id,"STARTED","COMPLETED",now);
        bills.finalizeTrackedBill(id);
        jdbc.update("UPDATE helper_booking_reservations SET released_at=? WHERE booking_id=? AND released_at IS NULL",at(now),id);
        if(lifecycle!=null&&lifecycle.enabled())jdbc.update("UPDATE booking_assignment_history SET status='COMPLETED',ended_at=? WHERE booking_id=? AND assignment_generation=?",at(now),id,b.assignmentGeneration());
        jdbc.update("UPDATE helper_overtime_requests SET status='CANCELLED',decided_at=? WHERE booking_id=? AND status='PENDING'",at(now),id);
        record(b,actor.id(),"job.completed",now);return bookings.find(id,false);
    }
    /** Provisional review-only MVP policy: an assigned Helper may cancel before travel, without financial actions. */
    @Transactional public Booking cancel(Authentication auth,long id,String reason){
        if(lifecycle!=null&&lifecycle.enabled()){lifecycle.cancel(auth,id,reason,null,"NORMAL");return bookings.find(id,false);}
        var actor=actors.participant(auth,true);var b=bookings.owned(actor,id,true);
        if(reason==null||reason.isBlank()||reason.length()>500)throw new ApiException(HttpStatus.BAD_REQUEST,"INVALID_REASON","A cancellation reason is required");
        Instant now=clock.instant();
        if(actor.role().equals("HELPER")&&"SCHEDULED".equals(b.bookingType())&&b.scheduledAt()!=null&&b.scheduledAt().isAfter(now)
                &&Set.of("ASSIGNED","EN_ROUTE").contains(b.status())&&scheduledReplacement!=null){
            if(hasFinancialRecord(id)||hasCancellationLedger(id)||hasStartedSession(id))
                throw new ApiException(HttpStatus.CONFLICT,"CANCELLATION_POLICY_REQUIRED","Booking state or financial records do not permit cancellation");
            scheduledReplacement.replaceCurrent(id,b.assignmentGeneration(),reason.trim(),actor.id());
            return bookings.find(id,false);
        }
        if(b.status().equals("CANCELLED"))return b;
        boolean customerSearching=actor.role().equals("CUSTOMER")&&b.status().equals("SEARCHING");
        boolean assignedHelper=actor.role().equals("HELPER")&&b.status().equals("ASSIGNED");
        if(!(customerSearching||assignedHelper)||hasFinancialRecord(id)||hasCancellationLedger(id)||hasStartedSession(id))
            throw new ApiException(HttpStatus.CONFLICT,"CANCELLATION_POLICY_REQUIRED","Booking state or financial records do not permit cancellation");
        jdbc.update("INSERT INTO cancellations(booking_id,cancelled_by,reason,cancelled_at) VALUES (?,?,?,?)",id,actor.id(),reason.trim(),at(now));
        bookings.transition(id,b.status(),"CANCELLED",now);
        cancellationCleanup.apply(id,now);
        record(b,actor.id(),"booking.cancelled",now);return bookings.find(id,false);
    }
    private boolean hasCancellationLedger(long id){return Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS(SELECT 1 FROM ledger_entries WHERE booking_id=?)",Boolean.class,id));}
    private boolean strictLifecycle(){return lifecycle!=null&&lifecycle.enabled();}
    private Instant instant(Object value){return value==null?null:((java.sql.Timestamp)value).toInstant();}
    private void requireExpectedGeneration(long id,Integer generation){
        if(generation==null)throw new ApiException(HttpStatus.BAD_REQUEST,"ASSIGNMENT_GENERATION_REQUIRED","The current assignment generation is required");
        lifecycle.requireGeneration(id,generation);
    }
    private void requireArrival(long id){
        if(!hasArrivalForCurrentGeneration(id))
            throw new ApiException(HttpStatus.CONFLICT,"HELPER_ARRIVAL_REQUIRED","The assigned Helper must confirm arrival before the Customer can retrieve a job code");
    }
    private boolean hasArrivalForCurrentGeneration(long id){
        if(!strictLifecycle())return Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS(SELECT 1 FROM bookings b JOIN booking_events e ON e.booking_id=b.id WHERE b.id=? AND b.status='EN_ROUTE' AND e.event_type='job.arrived')",Boolean.class,id));
        return Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS(SELECT 1 FROM bookings b JOIN booking_events e ON e.booking_id=b.id WHERE b.id=? AND b.status='EN_ROUTE' AND b.validated_arrived_at IS NOT NULL AND b.arrived_generation=b.assignment_generation AND e.event_type='job.arrived' AND e.assignment_generation=b.assignment_generation)",Boolean.class,id));
    }
    private void record(Booking b,long actor,String type,String payload,Instant now){
        bookings.event(b.id(),actor,type,payload,now);events.emit(b.id(),b.customerId(),type,now);events.emit(b.id(),b.helperId(),type,now);
    }
    private boolean hasStartedSession(long id){return Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS(SELECT 1 FROM job_sessions WHERE booking_id=? AND (otp_verified_at IS NOT NULL OR started_at IS NOT NULL OR ended_at IS NOT NULL))",Boolean.class,id));}
    private HelperWorkflowActor.Actor helper(Authentication auth){var a=actors.operationalParticipant(auth,true);if(!a.role().equals("HELPER"))throw HelperWorkflowActor.denied();return a;}
    private boolean hasEvent(long id,String type){
        if(lifecycle!=null&&lifecycle.enabled())return Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS(SELECT 1 FROM booking_events WHERE booking_id=? AND event_type=? AND assignment_generation=?)",Boolean.class,id,type,lifecycle.generation(id)));
        return Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS(SELECT 1 FROM booking_events WHERE booking_id=? AND event_type=?)",Boolean.class,id,type));
    }
    private boolean hasFinancialRecord(long id){return Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS(SELECT 1 FROM billing_records WHERE booking_id=?) OR EXISTS(SELECT 1 FROM payments WHERE booking_id=?)",Boolean.class,id,id));}
    private boolean hasPayments(long id){return Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS(SELECT 1 FROM payments WHERE booking_id=?)",Boolean.class,id));}
    private ApiException billingHold(){return new ApiException(HttpStatus.CONFLICT,"BILLING_POLICY_REVIEW_REQUIRED","Billing must be reconciled with actual approved service time before this transition");}
    private void record(Booking b,long actor,String type,Instant now){bookings.event(b.id(),actor,type,now);events.emit(b.id(),b.customerId(),type,now);events.emit(b.id(),b.helperId(),type,now);}
}
