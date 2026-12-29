package com.dosth.backend.service;

import com.dosth.backend.common.exception.ApiException;
import com.dosth.backend.config.HelperWorkflowProperties;
import com.dosth.backend.dto.HelperWorkflowDtos.*;
import com.dosth.backend.repository.HelperBookingRepository;
import java.time.*;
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
public class HelperOvertimeService {
    @org.springframework.beans.factory.annotation.Autowired(required=false) private com.dosth.backend.dynamic.DynamicFinancialSnapshot dynamic;
    private final JdbcTemplate jdbc;private final HelperWorkflowActor actors;private final HelperBookingRepository bookings;
    private final HelperWorkflowEvents events;private final HelperWorkflowProperties policy;private final Clock clock;
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    private ScheduledAvailabilityProtection scheduledProtection;
    public HelperOvertimeService(JdbcTemplate jdbc,HelperWorkflowActor actors,HelperBookingRepository bookings,
            HelperWorkflowEvents events,HelperWorkflowProperties policy,@Qualifier("helperMobileClock") Clock clock){this.jdbc=jdbc;this.actors=actors;this.bookings=bookings;this.events=events;this.policy=policy;this.clock=clock;}
    @Transactional public OvertimeResult request(Authentication auth,long booking,int minutes){
        var a=actors.operationalParticipant(auth,true);if(!a.role().equals("HELPER"))throw HelperWorkflowActor.denied();
        var b=bookings.owned(a,booking,true);Instant now=clock.instant();
        if(dynamic!=null)dynamic.requireHourlyOvertime(booking);
        if(!b.status().equals("STARTED"))throw new ApiException(HttpStatus.CONFLICT,"OVERTIME_INVALID_STATE","Overtime requires a started job");
        if(minutes<30||minutes%30!=0||minutes>policy.maxOvertimeMinutes())throw new ApiException(HttpStatus.BAD_REQUEST,"INVALID_OVERTIME_MINUTES","Use a permitted multiple of 30 minutes");
        jdbc.update("UPDATE helper_overtime_requests SET status='EXPIRED',decided_at=? WHERE booking_id=? AND status='PENDING' AND expires_at<=?",at(now),booking,at(now));
        if(Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS(SELECT 1 FROM helper_overtime_requests WHERE booking_id=? AND status='PENDING')",Boolean.class,booking)))throw new ApiException(HttpStatus.CONFLICT,"OVERTIME_ALREADY_PENDING","An overtime decision is already pending");
        long total=jdbc.queryForObject("SELECT COALESCE(sum(additional_minutes),0) FROM helper_overtime_requests WHERE booking_id=? AND status='APPROVED'",Long.class,booking);
        if(total+minutes>policy.maxOvertimeMinutes())throw conflict();
        Instant expiry=now.plus(policy.overtimeTimeout());
        long id=jdbc.queryForObject("INSERT INTO helper_overtime_requests(booking_id,helper_id,additional_minutes,status,expires_at) VALUES (?,?,?,'PENDING',?) RETURNING id",Long.class,booking,a.id(),minutes,at(expiry));
        bookings.event(booking,a.id(),"overtime.requested",now);events.emit(booking,b.customerId(),"overtime.requested",now);
        return new OvertimeResult(id,booking,minutes,"PENDING",expiry);
    }
    /** Customer module integration hook; no unapproved Customer decision HTTP route is published. */
    @Transactional(noRollbackFor=OvertimeExpired.class) public OvertimeResult decide(Authentication auth,long booking,long request,boolean approved){
        var a=actors.operationalParticipant(auth,false);if(!a.role().equals("CUSTOMER"))throw HelperWorkflowActor.denied();
        // Lock the Helper first, consistently with acceptance/window edits, before locking the booking.
        var snapshot=bookings.owned(a,booking,false);
        jdbc.queryForList("SELECT user_id FROM helper_profiles WHERE user_id=? FOR UPDATE",snapshot.helperId());
        var b=bookings.owned(a,booking,true);Instant now=clock.instant();
        var rows=jdbc.query("SELECT additional_minutes,status,expires_at FROM helper_overtime_requests WHERE id=? AND booking_id=? FOR UPDATE",(r,n)->new OvertimeResult(request,booking,r.getInt(1),r.getString(2),r.getObject(3,OffsetDateTime.class).toInstant()),request,booking);
        if(rows.isEmpty())throw new ApiException(HttpStatus.NOT_FOUND,"OVERTIME_REQUEST_NOT_FOUND","Overtime request is unavailable");var old=rows.getFirst();
        String status=approved?"APPROVED":"REJECTED";
        if(old.status().equals(status))return old;
        if(old.status().equals("EXPIRED"))throw new OvertimeExpired();
        if(old.status().equals("PENDING")&&!old.expiresAt().isAfter(now)){
            jdbc.update("UPDATE helper_overtime_requests SET status='EXPIRED',decided_at=? WHERE id=? AND status='PENDING'",at(now),request);
            bookings.event(booking,a.id(),"overtime.expired",now);events.emit(booking,b.helperId(),"overtime.expired",now);
            throw new OvertimeExpired();
        }
        if(!b.status().equals("STARTED")||!old.status().equals("PENDING"))throw conflict();
        if(approved){
            if(scheduledProtection!=null){
                var occupied=jdbc.query("SELECT occupied_start,occupied_end FROM helper_booking_reservations WHERE booking_id=? AND released_at IS NULL FOR UPDATE",
                        (r,n)->new Instant[]{r.getObject(1,OffsetDateTime.class).toInstant(),r.getObject(2,OffsetDateTime.class).toInstant()},booking);
                if(!occupied.isEmpty()){
                    Instant proposedServiceEnd=occupied.getFirst()[1].plusSeconds(old.minutes()*60L).minus(policy.travelBuffer());
                    if(!scheduledProtection.available(b.helperId(),booking,occupied.getFirst()[0],proposedServiceEnd))
                        throw new ApiException(HttpStatus.CONFLICT,"SCHEDULE_CONFLICT","The overtime extension would conflict with an upcoming scheduled booking");
                }
            }
            int changed=jdbc.update("""
                UPDATE helper_booking_reservations r SET occupied_end=r.occupied_end+(?*interval '1 minute')
                WHERE booking_id=? AND released_at IS NULL
                AND NOT EXISTS(SELECT 1 FROM helper_booking_reservations x WHERE x.helper_id=r.helper_id AND x.booking_id<>r.booking_id
                    AND x.released_at IS NULL AND x.occupied_start<r.occupied_end+(?*interval '1 minute') AND x.occupied_end>r.occupied_start)
                AND (?<>'SCHEDULED' OR EXISTS(SELECT 1 FROM helper_availability_windows w WHERE w.helper_id=r.helper_id
                    AND w.starts_at<=r.occupied_start AND w.ends_at>=r.occupied_end+(?*interval '1 minute')))
                """,old.minutes(),booking,old.minutes(),b.bookingType(),old.minutes());
            if(changed!=1)throw conflict();
        }
        jdbc.update("UPDATE helper_overtime_requests SET status=?,decided_by=?,decided_at=? WHERE id=?",status,a.id(),at(now),request);
        bookings.event(booking,a.id(),"overtime."+status.toLowerCase(),now);events.emit(booking,b.helperId(),"overtime."+status.toLowerCase(),now);
        return new OvertimeResult(request,booking,old.minutes(),status,old.expiresAt());
    }
    public static class OvertimeExpired extends ApiException {
        public OvertimeExpired(){super(HttpStatus.CONFLICT,"OVERTIME_REQUEST_EXPIRED","The overtime decision window has expired");}
    }
}
