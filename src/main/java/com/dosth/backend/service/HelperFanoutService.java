package com.dosth.backend.service;

import com.dosth.backend.config.HelperWorkflowProperties;
import com.dosth.backend.repository.HelperBookingRepository;
import java.time.*;
import java.util.*;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import static com.dosth.backend.repository.HelperBookingRepository.at;

/** Durable bounded round fan-out. Offers become actionable together after discovery finishes. */
@Service
@ConditionalOnProperty(name="helper.workflows.enabled",havingValue="true")
public class HelperFanoutService {
    @org.springframework.beans.factory.annotation.Autowired private HelperDispatchDiagnostics diagnostics;
    @org.springframework.beans.factory.annotation.Autowired private com.dosth.backend.config.HelperMobileProperties mobileProperties;
    private final JdbcTemplate jdbc;private final HelperBookingRepository bookings;private final HelperNearbyService nearby;
    private final HelperSchedulingService schedules;private final HelperWorkflowEvents events;private final HelperWorkflowProperties policy;private final Clock clock;
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    private BookingAssignmentLifecycle lifecycle;
    public HelperFanoutService(JdbcTemplate jdbc,HelperBookingRepository bookings,HelperNearbyService nearby,HelperSchedulingService schedules,
            HelperWorkflowEvents events,HelperWorkflowProperties policy,@Qualifier("helperMobileClock") Clock clock){
        this.jdbc=jdbc;this.bookings=bookings;this.nearby=nearby;this.schedules=schedules;this.events=events;this.policy=policy;this.clock=clock;
    }
    public boolean enabled(){return policy.fanout().enabled();}
    @Transactional public void start(long id){
        var b=bookings.find(id,true);if(!b.status().equals("SEARCHING"))return;
        Instant now=clock.instant();
        if(b.scheduledAt()!=null&&b.scheduledAt().minus(policy.scheduledLeadTime()).isAfter(now)){
            events.emit(id,null,"dispatch.work",b.scheduledAt().minus(policy.scheduledLeadTime()));return;
        }
        if(lifecycle!=null&&lifecycle.enabled()){
            lifecycle.beginSearch(id,now);if(lifecycle.exhaustSearchIfDue(b,now))return;
        }
        if(Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS(SELECT 1 FROM helper_dispatch_attempts WHERE booking_id=? AND status='OPEN')",Boolean.class,id)))return;
        int number=policy.lifecycle().enabled()?jdbc.queryForObject("SELECT COALESCE(max(attempt_number),0)+1 FROM helper_dispatch_attempts WHERE booking_id=? AND assignment_generation=?",Integer.class,id,b.assignmentGeneration()):
            jdbc.queryForObject("SELECT COALESCE(max(attempt_number),0)+1 FROM helper_dispatch_attempts WHERE booking_id=?",Integer.class,id);
        if(number>policy.maxAttempts()){
            if(lifecycle!=null)lifecycle.stopSearch(id,now);
            bookings.transition(id,"SEARCHING","NO_HELPER",now);bookings.event(id,b.customerId(),"booking.no_helper",now);events.emit(id,b.customerId(),"booking.no_helper",now);return;
        }
        double radius=Math.min(100_000,policy.radiusMeters()*Math.pow(policy.radiusExpansion(),number-1));
        diagnostics.prefilter(jdbc,b.categoryId(),now.minus(mobileProperties.locationMaxAge()));
        long upper=jdbc.queryForObject("SELECT COALESCE(max(user_id),0) FROM helper_profiles",Long.class);
        if(policy.lifecycle().enabled())jdbc.update("""
            INSERT INTO helper_dispatch_attempts(booking_id,attempt_number,radius_meters,status,expires_at,fanout_complete,fanout_upper_id,notification_complete,assignment_generation)
            VALUES (?,?,?,'OPEN',?,false,?,false,?)
            """,id,number,radius,at(now.plus(policy.offerTimeout())),upper,b.assignmentGeneration());
        else jdbc.update("""
            INSERT INTO helper_dispatch_attempts(booking_id,attempt_number,radius_meters,status,expires_at,fanout_complete,fanout_upper_id,notification_complete)
            VALUES (?,?,?,'OPEN',?,false,?,false)
            """,id,number,radius,at(now.plus(policy.offerTimeout())),upper);
        events.emit(id,null,"dispatch.fanout",now);
    }
    @Transactional public void page(long id){
        var snapshot=bookings.find(id,false);if(!snapshot.status().equals("SEARCHING"))return;
        var rows=jdbc.queryForList("SELECT id,fanout_cursor,fanout_upper_id,radius_meters FROM helper_dispatch_attempts WHERE booking_id=? AND status='OPEN' AND NOT fanout_complete",id);
        if(rows.isEmpty())return;var s=rows.getFirst();long attempt=((Number)s.get("id")).longValue(),cursor=((Number)s.get("fanout_cursor")).longValue(),upper=((Number)s.get("fanout_upper_id")).longValue();
        Instant discovery=clock.instant();
        var page=nearby.page(id,snapshot.categoryId(),snapshot.latitude(),snapshot.longitude(),((Number)s.get("radius_meters")).doubleValue(),cursor,upper,policy.fanout().pageSize(),ids->schedules.available(ids,snapshot,discovery));
        // Eligibility locks precede booking lock, matching acceptance's lock order.
        var b=bookings.find(id,true);if(!b.status().equals("SEARCHING"))return;
        if(lifecycle!=null&&lifecycle.exhaustSearchIfDue(b,clock.instant()))return;
        var current=jdbc.queryForList("SELECT fanout_cursor FROM helper_dispatch_attempts WHERE id=? AND status='OPEN' AND NOT fanout_complete FOR UPDATE",attempt);
        if(current.isEmpty()||((Number)current.getFirst().get("fanout_cursor")).longValue()!=cursor)return;
        Instant now=clock.instant(),expiry=now.plus(policy.offerTimeout());
        for(var c:page.candidates())if(schedules.available(c.helperId(),b,now))storeOffer(attempt,b,c.helperId(),now,expiry);
        boolean complete=page.cursor()>=upper;
        jdbc.update("UPDATE helper_dispatch_attempts SET fanout_cursor=?,fanout_complete=?,fanout_updated_at=?,expires_at=?,opened_at=CASE WHEN ? THEN ? ELSE NULL END WHERE id=?",
            page.cursor(),complete,at(now),at(expiry),complete,at(now),attempt);
        if(!complete){events.emit(id,null,"dispatch.fanout",now);return;}
        // Every persisted offer gets at least one complete policy window after round opening.
        jdbc.update("UPDATE helper_job_offers SET expires_at=? WHERE attempt_id=? AND status='PENDING'",at(expiry),attempt);
        diagnostics.latency(HelperDispatchDiagnostics.Stage.OFFERS_READY,
            jdbc.queryForObject("SELECT created_at FROM bookings WHERE id=?",java.sql.Timestamp.class,id).toInstant(),now);
        events.emit(id,null,"dispatch.notify",now);
        boolean any=Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS(SELECT 1 FROM helper_job_offers WHERE attempt_id=? AND status='PENDING')",Boolean.class,attempt));
        events.emit(id,null,"dispatch.timeout",any?expiry:now);
    }
    private void storeOffer(long attempt,com.dosth.backend.dto.HelperWorkflowDtos.Booking b,long helper,Instant now,Instant expiry){
        if(policy.lifecycle().enabled())jdbc.update("""
            INSERT INTO helper_job_offers(attempt_id,booking_id,helper_id,status,created_at,expires_at,assignment_generation)
            VALUES (?,?,?,'PENDING',?,?,?) ON CONFLICT(attempt_id,helper_id) DO NOTHING
            """,attempt,b.id(),helper,at(now),at(expiry),b.assignmentGeneration());
        else jdbc.update("""
            INSERT INTO helper_job_offers(attempt_id,booking_id,helper_id,status,created_at,expires_at)
            VALUES (?,?,?,'PENDING',?,?) ON CONFLICT(attempt_id,helper_id) DO NOTHING
            """,attempt,b.id(),helper,at(now),at(expiry));
    }
    @Transactional public void notifyPage(long id){
        var b=bookings.find(id,true);if(!b.status().equals("SEARCHING"))return;
        var rows=jdbc.queryForList("SELECT id,notification_cursor FROM helper_dispatch_attempts WHERE booking_id=? AND status='OPEN' AND fanout_complete AND NOT notification_complete FOR UPDATE",id);
        if(rows.isEmpty())return;var row=rows.getFirst();long attempt=((Number)row.get("id")).longValue(),cursor=((Number)row.get("notification_cursor")).longValue();
        var ids=jdbc.queryForList("SELECT helper_id FROM helper_job_offers WHERE attempt_id=? AND helper_id>? AND status='PENDING' AND expires_at>? ORDER BY helper_id LIMIT ?",Long.class,attempt,cursor,at(clock.instant()),policy.fanout().pageSize());
        for(long helper:ids)events.emit(id,helper,"dispatch.request",clock.instant());
        jdbc.update("UPDATE helper_dispatch_attempts SET notification_cursor=?,notification_complete=?,fanout_updated_at=? WHERE id=?",
            ids.isEmpty()?cursor:ids.getLast(),ids.size()<policy.fanout().pageSize(),at(clock.instant()),attempt);
        if(ids.size()==policy.fanout().pageSize())events.emit(id,null,"dispatch.notify",clock.instant());
    }
    @Transactional public void recover(){
        if(!enabled())return;
        var ids=jdbc.queryForList("SELECT booking_id FROM helper_dispatch_attempts WHERE status='OPEN' AND (NOT fanout_complete OR NOT notification_complete) ORDER BY fanout_updated_at LIMIT 50",Long.class);
        for(long id:ids){var b=bookings.find(id,true);if(!b.status().equals("SEARCHING"))continue;
            var rows=jdbc.queryForList("SELECT fanout_complete FROM helper_dispatch_attempts WHERE booking_id=? AND status='OPEN'",id);if(rows.isEmpty())continue;
            String type=Boolean.TRUE.equals(rows.getFirst().get("fanout_complete"))?"dispatch.notify":"dispatch.fanout";
            if(!Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS(SELECT 1 FROM outbox WHERE aggregate_type='HELPER_MOBILE' AND aggregate_id=? AND event_type=? AND helper_consumed_at IS NULL AND status IN ('PENDING','PUBLISHED'))",Boolean.class,id,type)))events.emit(id,null,type,clock.instant());
        }
    }
    public boolean preparing(long id){return enabled()&&Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS(SELECT 1 FROM helper_dispatch_attempts WHERE booking_id=? AND status='OPEN' AND NOT fanout_complete)",Boolean.class,id));}
}
