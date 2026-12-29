package com.dosth.backend.service;

import com.dosth.backend.common.exception.ApiException;
import com.dosth.backend.config.HelperWorkflowProperties;
import com.dosth.backend.dto.HelperWorkflowDtos.*;
import java.math.RoundingMode;
import java.time.*;
import java.util.*;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import static com.dosth.backend.repository.HelperBookingRepository.at;

@Service
@ConditionalOnProperty(name="helper.workflows.enabled",havingValue="true")
public class HelperSchedulingService {
    private final JdbcTemplate jdbc;private final HelperMobileActor actors;private final HelperWorkflowProperties policy;private final Clock clock;
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    private com.dosth.backend.config.ScheduledFulfilmentProperties scheduledPolicy;
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    private ScheduledAvailabilityProtection scheduledProtection;
    public HelperSchedulingService(JdbcTemplate jdbc,HelperMobileActor actors,HelperWorkflowProperties policy,@Qualifier("helperMobileClock") Clock clock){this.jdbc=jdbc;this.actors=actors;this.policy=policy;this.clock=clock;}
    @Transactional public List<Window> read(Authentication auth){return windows(actors.requireOperationalHelper(auth,false));}
    @Transactional public List<Window> save(Authentication auth,List<Window> requested){
        long id=actors.requireOperationalHelper(auth,true);Instant now=clock.instant();
        if(requested==null||requested.size()>100||requested.stream().anyMatch(Objects::isNull))throw invalid();
        List<Window> sorted=requested.stream().sorted(Comparator.comparing(Window::startsAt,Comparator.nullsFirst(Comparator.naturalOrder()))).toList();
        Instant previous=null;
        for(Window w:sorted){
            try{ZoneId.of(w.zoneId());}catch(Exception e){throw invalid();}
            if(w.startsAt()==null||w.endsAt()==null||!w.startsAt().isAfter(now)||!w.endsAt().isAfter(w.startsAt())
                    ||previous!=null&&w.startsAt().isBefore(previous))throw invalid();
            previous=w.endsAt();
        }
        var reservations=jdbc.query("SELECT occupied_start,occupied_end FROM helper_booking_reservations WHERE helper_id=? AND released_at IS NULL AND occupied_end>?",
            (r,n)->new Instant[]{r.getObject(1,OffsetDateTime.class).toInstant(),r.getObject(2,OffsetDateTime.class).toInstant()},id,at(now));
        for(var r:reservations)if(sorted.stream().noneMatch(w->!w.startsAt().isAfter(r[0])&&!w.endsAt().isBefore(r[1])))throw conflict();
        jdbc.update("DELETE FROM helper_availability_windows WHERE helper_id=?",id);
        jdbc.update("INSERT INTO helper_scheduling_preferences(helper_id,availability_configured,updated_at) VALUES (?,true,?) "
                + "ON CONFLICT(helper_id) DO UPDATE SET availability_configured=true,updated_at=excluded.updated_at",id,at(now));
        for(Window w:sorted)jdbc.update("INSERT INTO helper_availability_windows(helper_id,starts_at,ends_at,zone_id) VALUES (?,?,?,?)",id,at(w.startsAt()),at(w.endsAt()),w.zoneId());
        return windows(id);
    }
    @Transactional(readOnly=true) public boolean availabilityConfigured(Authentication auth){
        long id=actors.requireOperationalHelperReadOnly(auth);
        return Boolean.TRUE.equals(jdbc.queryForObject("SELECT COALESCE((SELECT availability_configured FROM helper_scheduling_preferences WHERE helper_id=?),false)",Boolean.class,id));
    }
    public Instant start(Booking b,Instant now){if("SCHEDULED".equals(b.bookingType())&&b.scheduledAt()==null)throw conflict();return "SCHEDULED".equals(b.bookingType())?b.scheduledAt():now;}
    public Instant end(Booking b,Instant now){return serviceEnd(b,now).plus(policy.travelBuffer());}
    private Instant serviceEnd(Booking b,Instant now){return start(b,now).plusSeconds(b.estimatedHours().multiply(java.math.BigDecimal.valueOf(3600)).setScale(0,RoundingMode.CEILING).longValueExact());}
    /** Same availability policy as acceptance, evaluated in one bounded discovery query. */
    public Set<Long> available(List<Long> helpers,Booking b,Instant now){
        if(helpers.isEmpty())return Set.of();
        if(helpers.size()>250)throw new IllegalArgumentException("Discovery availability batch exceeds 250 Helpers");
        Instant start=start(b,now),end=end(b,now);
        if("SCHEDULED".equals(b.bookingType())&&start.isBefore(now))return Set.of();
        String values=String.join(",",Collections.nCopies(helpers.size(),"(?::bigint)"));
        List<Object> args=new ArrayList<>(helpers);
        args.add(b.bookingType());args.add(b.id());args.add(at(now));
        args.add(b.bookingType());args.add(at(start));args.add(at(end));
        args.add(b.id());args.add(at(end));args.add(at(start));
        args.add(b.id());args.add(at(end));args.add(policy.travelBuffer().toSeconds());args.add(at(start));
        Set<Long> available=new HashSet<>(jdbc.query("""
            WITH candidates(helper_id) AS (VALUES %s)
            SELECT c.helper_id FROM candidates c
            WHERE (?<>'INSTANT' OR NOT EXISTS(SELECT 1 FROM bookings x WHERE x.helper_id=c.helper_id AND x.id<>?
                AND x.status IN ('ASSIGNED','EN_ROUTE','STARTED') AND COALESCE(x.scheduled_at,x.assigned_at,x.created_at)<=?))
            AND (?<>'SCHEDULED' OR NOT EXISTS(SELECT 1 FROM helper_scheduling_preferences p WHERE p.helper_id=c.helper_id AND p.availability_configured)
                OR EXISTS(SELECT 1 FROM helper_availability_windows w WHERE w.helper_id=c.helper_id AND w.starts_at<=? AND w.ends_at>=?))
            AND NOT EXISTS(SELECT 1 FROM helper_booking_reservations r WHERE r.helper_id=c.helper_id AND r.booking_id<>?
                AND r.released_at IS NULL AND r.occupied_start<? AND r.occupied_end>?)
            AND NOT EXISTS(SELECT 1 FROM bookings x WHERE x.helper_id=c.helper_id AND x.id<>? AND x.status IN ('ASSIGNED','EN_ROUTE','STARTED')
                AND NOT EXISTS(SELECT 1 FROM helper_booking_reservations r WHERE r.booking_id=x.id AND r.released_at IS NULL)
                AND (x.status='STARTED' OR (COALESCE(x.scheduled_at,x.assigned_at,x.created_at)<? AND
                    COALESCE(x.scheduled_at,x.assigned_at,x.created_at)+(x.estimated_hours*3600+?)*interval '1 second'>?)))
            """.formatted(values),(r,n)->r.getLong(1),args.toArray()));
        return scheduledProtection==null?available:scheduledProtection.available(available,b.id(),start,serviceEnd(b,now));
    }
    public boolean available(long helper,Booking b,Instant now){
        Instant start=start(b,now),end=end(b,now);
        // An overdue reservation never makes unfinished work available for another immediate assignment.
        if("INSTANT".equals(b.bookingType())&&Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS(SELECT 1 FROM bookings WHERE helper_id=? AND id<>? AND status IN ('ASSIGNED','EN_ROUTE','STARTED') AND COALESCE(scheduled_at,assigned_at,created_at)<=?)",Boolean.class,helper,b.id(),at(now))))return false;
        if("SCHEDULED".equals(b.bookingType())){
            if(start.isBefore(now))return false;
            boolean configured=Boolean.TRUE.equals(jdbc.queryForObject("SELECT COALESCE((SELECT availability_configured FROM helper_scheduling_preferences WHERE helper_id=?),false)",Boolean.class,helper));
            if(configured&&!Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS(SELECT 1 FROM helper_availability_windows WHERE helper_id=? AND starts_at<=? AND ends_at>=?)",Boolean.class,helper,at(start),at(end))))return false;
        }
        if(Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS(SELECT 1 FROM helper_booking_reservations WHERE helper_id=? AND booking_id<>? AND released_at IS NULL AND occupied_start<? AND occupied_end>?)",Boolean.class,helper,b.id(),at(end),at(start))))return false;
        // Legacy assignments are also checked: V8 deliberately does not rewrite/backfill other developers' bookings.
        boolean conflicts=Boolean.TRUE.equals(jdbc.queryForObject("""
            SELECT EXISTS(SELECT 1 FROM bookings x WHERE x.helper_id=? AND x.id<>? AND x.status IN ('ASSIGNED','EN_ROUTE','STARTED')
            AND NOT EXISTS(SELECT 1 FROM helper_booking_reservations r WHERE r.booking_id=x.id AND r.released_at IS NULL)
            AND (x.status='STARTED' OR (COALESCE(x.scheduled_at,x.assigned_at,x.created_at)<? AND
                COALESCE(x.scheduled_at,x.assigned_at,x.created_at)+(x.estimated_hours*3600+?)*interval '1 second'>?)))
            """,Boolean.class,helper,b.id(),at(end),policy.travelBuffer().toSeconds(),at(start)));
        return !conflicts&&(scheduledProtection==null||scheduledProtection.available(helper,b.id(),start,serviceEnd(b,now)));
    }
    @Transactional(propagation=Propagation.MANDATORY)
    public void reserve(long helper,Booking booking,Instant now){
        // Serialize reservation writers for one Helper before checking availability. The
        // exclusion constraint remains the database backstop, while this row lock avoids
        // concurrent speculative inserts deadlocking instead of returning a clean conflict.
        if(jdbc.query("SELECT user_id FROM helper_profiles WHERE user_id=? FOR UPDATE",(r,n)->r.getLong(1),helper).isEmpty())throw conflict();
        if(!available(helper,booking,now))throw conflict();
        boolean replaceableReservation=policy.lifecycle().enabled()
                ||("SCHEDULED".equals(booking.bookingType())&&scheduledPolicy!=null&&scheduledPolicy.enabled());
        if(replaceableReservation){
            try{
                int changed=jdbc.update("""
                    INSERT INTO helper_booking_reservations(booking_id,helper_id,occupied_start,occupied_end,assignment_generation)
                    VALUES (?,?,?,?,?) ON CONFLICT(booking_id) DO UPDATE SET helper_id=excluded.helper_id,occupied_start=excluded.occupied_start,
                        occupied_end=excluded.occupied_end,assignment_generation=excluded.assignment_generation,released_at=NULL
                    WHERE helper_booking_reservations.released_at IS NOT NULL
                    """,booking.id(),helper,at(start(booking,now)),at(end(booking,now)),booking.assignmentGeneration());
                if(changed!=1)throw conflict();return;
            }catch(DataIntegrityViolationException e){throw conflict();}
        }
        try{jdbc.update("INSERT INTO helper_booking_reservations(booking_id,helper_id,occupied_start,occupied_end) VALUES (?,?,?,?)",booking.id(),helper,at(start(booking,now)),at(end(booking,now)));}
        catch(DataIntegrityViolationException e){throw conflict();}
    }
    private List<Window> windows(long id){return jdbc.query("SELECT starts_at,ends_at,zone_id FROM helper_availability_windows WHERE helper_id=? AND ends_at>? ORDER BY starts_at",(r,n)->new Window(r.getObject(1,OffsetDateTime.class).toInstant(),r.getObject(2,OffsetDateTime.class).toInstant(),r.getString(3)),id,at(clock.instant()));}
    private ApiException invalid(){return new ApiException(HttpStatus.BAD_REQUEST,"INVALID_WINDOWS","Use non-overlapping future windows and a valid timezone");}
    private ApiException conflict(){return new ApiException(HttpStatus.CONFLICT,"SCHEDULE_CONFLICT","Confirmed work or another reservation conflicts with this schedule");}
}
