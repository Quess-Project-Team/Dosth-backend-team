package com.dosth.backend.service;

import com.dosth.backend.dto.*;
import com.dosth.backend.dto.HelperWorkflowDtos.*;
import com.fasterxml.jackson.annotation.JsonUnwrapped;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;
import java.time.*;
import java.util.List;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;

/** REST reconciliation view; persisted events recover arrival without altering the shared status enum. */
@Service
@ConditionalOnProperty(name="helper.workflows.enabled",havingValue="true")
public class HelperBookingViewService {
    private final JdbcTemplate jdbc;private final HelperWorkflowActor actors;private final HelperBookingReadSupport read;
    private final BillService bills;private final EarningsService earnings;private final Clock clock;
    private final PaymentService payments;
    private final com.dosth.backend.repository.HelperBookingRepository bookings;
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    private ScheduledFulfilmentProjectionService scheduledProjection;
    public HelperBookingViewService(JdbcTemplate jdbc,HelperWorkflowActor actors,HelperBookingReadSupport read,BillService bills,EarningsService earnings,@Qualifier("helperMobileClock")Clock clock,PaymentService payments,com.dosth.backend.repository.HelperBookingRepository bookings){
        this.jdbc=jdbc;this.actors=actors;this.read=read;this.bills=bills;this.earnings=earnings;this.clock=clock;
        this.payments=payments;
        this.bookings=bookings;
    }
    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record Timeline(Instant createdAt,Instant assignedAt,Instant enRouteAt,Instant arrivedAt,Instant startedAt,Instant completedAt,Instant cancelledAt){}
    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record View(@JsonUnwrapped Booking booking,String displayState,Timeline timeline,List<HelperBookingReadSupport.Task> tasks,
            HelperBookingReadSupport.PricePreview pricePreview,BillingRecordDto recordedBill,HelperEarningsResponse postedEarnings,
            List<OvertimeResult> overtimeRequests,long elapsedSeconds,String durationBasis,String locationVisibility,String customerContactVisibility,Instant serverTime,
            BookingBillResponse billingSummary,String earningsState,
            @JsonInclude(JsonInclude.Include.NON_NULL) ScheduledFulfilmentProjectionService.Progress scheduledFulfilment){}
    @Transactional(isolation=Isolation.REPEATABLE_READ)
    public View render(Authentication auth,Booking snapshot){
        var actor=actors.participant(auth,false);
        var b=bookings.owned(actor,snapshot.id(),false);
        String generation=b.assignmentGeneration()==0?"":" AND assignment_generation="+b.assignmentGeneration();
        var timeline=jdbc.queryForObject("""
            SELECT b.created_at,b.assigned_at,
            (SELECT min(occurred_at) FROM booking_events WHERE booking_id=b.id AND event_type='job.en_route'%s) en_route,
            (SELECT min(occurred_at) FROM booking_events WHERE booking_id=b.id AND event_type='job.arrived'%s) arrived,
            (SELECT min(cancelled_at) FROM cancellations WHERE booking_id=b.id) cancelled
            FROM bookings b WHERE b.id=?
            """.formatted(generation,generation),(r,n)->new Timeline(time(r.getObject(1,OffsetDateTime.class)),time(r.getObject(2,OffsetDateTime.class)),time(r.getObject(3,OffsetDateTime.class)),time(r.getObject(4,OffsetDateTime.class)),b.startedAt(),b.endedAt(),time(r.getObject(5,OffsetDateTime.class))),b.id());
        Instant now=clock.instant();
        var overtime=jdbc.query("SELECT id,additional_minutes,CASE WHEN status='PENDING' AND expires_at<=? THEN 'EXPIRED' ELSE status END,expires_at FROM helper_overtime_requests WHERE booking_id=? ORDER BY id DESC",
            (r,n)->new OvertimeResult(r.getLong(1),b.id(),r.getInt(2),r.getString(3),time(r.getObject(4,OffsetDateTime.class))),now.atOffset(ZoneOffset.UTC),b.id());
        var bill=bills.findBillByBookingId(b.id()).orElse(null);
        var posted=actor.role().equals("HELPER")?earnings.getBookingEarnings(actor.id(),b.id()):null;
        return new View(b,b.status().equals("EN_ROUTE")&&timeline.arrivedAt()!=null?"ARRIVED":b.status(),timeline,read.tasks(b.id()),read.estimate(b.id()),
            bill,posted,overtime,
            b.startedAt()==null?0:Math.max(0,Duration.between(b.startedAt(),b.endedAt()==null?now:b.endedAt()).getSeconds()),
            "SERVER_JOB_SESSION","OWNED_PARTICIPANTS_ONLY","NOT_EXPOSED_POLICY_PENDING",now,
            bill==null?null:payments.getBillForUser(actor.id(),actor.role(),b.id()),posted!=null&&posted.totalElements()>0?"POSTED_PAYMENT_LEDGER":"NOT_VERIFIED_PAID",
            scheduledProjection==null?null:scheduledProjection.get(b.id()));
    }
    @Transactional(isolation=Isolation.REPEATABLE_READ)
    public Page<View> render(Authentication auth,Page<Booking> bookings){return new Page<>(bookings.content().stream().map(b->render(auth,b)).toList(),bookings.page(),bookings.size(),bookings.totalElements(),bookings.dateBasis(),bookings.zone(),bookings.from(),bookings.to());}
    @Transactional(isolation=Isolation.REPEATABLE_READ)
    public Page<View> upcomingScheduled(Authentication auth,int page,int size){
        if(scheduledProjection==null)throw new com.dosth.backend.common.exception.ApiException(
                org.springframework.http.HttpStatus.SERVICE_UNAVAILABLE,"SCHEDULED_FULFILMENT_NOT_ENABLED","Scheduled fulfilment is not active");
        var actor=actors.participant(auth,false);
        return render(auth,bookings.upcomingScheduled(actor,page,size,clock.instant()));
    }
    private static Instant time(OffsetDateTime t){return t==null?null:t.toInstant();}
}
