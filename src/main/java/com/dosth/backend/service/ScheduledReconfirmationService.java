package com.dosth.backend.service;

import com.dosth.backend.common.exception.ApiException;
import com.dosth.backend.dto.HelperWorkflowDtos.ReconfirmationResult;
import java.time.Clock;
import java.time.Instant;
import java.time.OffsetDateTime;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import static com.dosth.backend.repository.HelperBookingRepository.at;

@Service
@ConditionalOnProperty(name="scheduled-fulfilment.enabled",havingValue="true")
public class ScheduledReconfirmationService {
    private final JdbcTemplate jdbc;
    private final HelperMobileActor actors;
    private final HelperWorkflowEvents events;
    private final Clock clock;
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    private ScheduledFulfilmentMetrics metrics;

    public ScheduledReconfirmationService(JdbcTemplate jdbc,HelperMobileActor actors,HelperWorkflowEvents events,
            @Qualifier("helperMobileClock") Clock clock) {
        this.jdbc=jdbc; this.actors=actors; this.events=events; this.clock=clock;
    }

    @Transactional public ReconfirmationResult respond(Authentication auth,long bookingId,int expectedGeneration,boolean available) {
        long helper=actors.requireOperationalHelper(auth,true);
        var booking=jdbc.query("""
                SELECT helper_id,booking_type::text,status::text,scheduled_at,assignment_generation,customer_id
                FROM bookings WHERE id=? FOR UPDATE
                """,(r,n)->new BookingState((Long)r.getObject(1),r.getString(2),r.getString(3),
                        r.getObject(4,OffsetDateTime.class)==null?null:r.getObject(4,OffsetDateTime.class).toInstant(),r.getInt(5),r.getLong(6)),bookingId)
                .stream().findFirst().orElseThrow(this::missing);
        if(!"SCHEDULED".equals(booking.type())||!java.util.Objects.equals(booking.helperId(),helper))throw missing();
        if(booking.generation()!=expectedGeneration)throw conflict("STALE_ASSIGNMENT","The scheduled assignment has changed");
        if(!java.util.Set.of("ASSIGNED","EN_ROUTE").contains(booking.status()))throw conflict("SCHEDULED_ASSIGNMENT_UNAVAILABLE","This scheduled assignment cannot be reconfirmed");
        var state=jdbc.query("""
                SELECT reconfirmation_status,reconfirmed_at,reconfirmation_deadline_at,readiness_due_at
                FROM scheduled_fulfilment_assignments WHERE booking_id=? AND assignment_generation=? AND helper_id=? FOR UPDATE
                """,(r,n)->new State(r.getString(1),timestamp(r.getObject(2)),r.getObject(3,OffsetDateTime.class).toInstant(),
                        r.getObject(4,OffsetDateTime.class).toInstant()),bookingId,expectedGeneration,helper)
                .stream().findFirst().orElseThrow(()->conflict("SCHEDULED_LIFECYCLE_MISSING","Scheduled lifecycle state is unavailable"));
        Instant now=clock.instant();
        if("CONFIRMED".equals(state.status())){
            if(available)return result(bookingId,expectedGeneration,state.status(),state.respondedAt(),state.deadline(),state.readiness());
            throw conflict("RECONFIRMATION_ALREADY_RECORDED","The helper already confirmed this assignment");
        }
        if("UNAVAILABLE".equals(state.status())){
            if(!available)return result(bookingId,expectedGeneration,state.status(),state.respondedAt(),state.deadline(),state.readiness());
            throw conflict("RECONFIRMATION_ALREADY_RECORDED","The helper already reported this assignment unavailable");
        }
        if("MISSED".equals(state.status())||now.isAfter(state.deadline()))
            throw conflict("RECONFIRMATION_DEADLINE_PASSED","The scheduled reconfirmation deadline has passed");
        String result=available?"CONFIRMED":"UNAVAILABLE";
        if(metrics!=null)metrics.record(ScheduledFulfilmentMetrics.Stage.RECONFIRMATION,
                available?ScheduledFulfilmentMetrics.Outcome.CONFIRMED:ScheduledFulfilmentMetrics.Outcome.UNAVAILABLE);
        jdbc.update("UPDATE scheduled_fulfilment_assignments SET reconfirmation_status=?,reconfirmed_at=?,updated_at=? WHERE booking_id=? AND assignment_generation=? AND reconfirmation_status='PENDING'",
                result,at(now),at(now),bookingId,expectedGeneration);
        if(available){
            events.emit(bookingId,booking.customerId(),"scheduled.helper.reconfirmed",now,expectedGeneration);
        }else{
            events.emit(bookingId,null,"scheduled.replacement.requested",now,expectedGeneration);
        }
        return result(bookingId,expectedGeneration,result,now,state.deadline(),state.readiness());
    }

    @Transactional public void expire(long bookingId,int generation) {
        var rows=jdbc.query("""
                SELECT s.reconfirmation_status,s.reconfirmation_deadline_at,b.assignment_generation
                FROM scheduled_fulfilment_assignments s JOIN bookings b ON b.id=s.booking_id
                WHERE s.booking_id=? AND s.assignment_generation=? AND b.assignment_generation=?
                  AND b.status IN ('ASSIGNED','EN_ROUTE') FOR UPDATE OF s,b
                """,(r,n)->new ExpiryState(r.getString(1),r.getObject(2,OffsetDateTime.class).toInstant()),bookingId,generation,generation);
        if(rows.isEmpty()||!"PENDING".equals(rows.getFirst().status()))return;
        Instant now=clock.instant();var state=rows.getFirst();
        if(state.deadline().isAfter(now)){
            events.emit(bookingId,null,"scheduled.reconfirmation.deadline",state.deadline(),generation);return;
        }
        int changed=jdbc.update("UPDATE scheduled_fulfilment_assignments SET reconfirmation_status='MISSED',updated_at=? WHERE booking_id=? AND assignment_generation=? AND reconfirmation_status='PENDING'",at(now),bookingId,generation);
        if(changed==1)events.emit(bookingId,null,"scheduled.replacement.requested",now,generation);
    }

    private ReconfirmationResult result(long booking,int generation,String status,Instant responded,Instant deadline,Instant readiness){
        return new ReconfirmationResult(booking,generation,status,responded,deadline,readiness);
    }
    private Instant timestamp(Object value){return value==null?null:((java.sql.Timestamp)value).toInstant();}
    private ApiException missing(){return new ApiException(HttpStatus.NOT_FOUND,"BOOKING_NOT_FOUND","Scheduled booking is unavailable");}
    private ApiException conflict(String code,String message){return new ApiException(HttpStatus.CONFLICT,code,message);}
    private record BookingState(Long helperId,String type,String status,Instant scheduledAt,int generation,long customerId){}
    private record State(String status,Instant respondedAt,Instant deadline,Instant readiness){}
    private record ExpiryState(String status,Instant deadline){}
}
