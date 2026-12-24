package com.dosth.backend.service;

import com.dosth.backend.common.exception.ApiException;
import com.dosth.backend.dto.MapsDtos.Coordinates;
import com.dosth.backend.repository.HelperBookingRepository;
import java.time.*;
import java.util.Set;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;

/** A coherent, short DB snapshot; no external provider is invoked while participant locks are held. */
@Service
public class BookingRouteSnapshotService {
    public record Snapshot(long user,long helper,int generation,String state,Coordinates origin,Coordinates destination,
            Instant capturedAt,Instant freshUntil,double directMeters){}
    private final HelperWorkflowActor actors; private final HelperBookingRepository bookings;
    private final HelperMobilePresenceStore presence; private final JdbcTemplate jdbc; private final Clock clock;
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    private com.dosth.backend.config.HelperMobileProperties mobileProperties;
    public BookingRouteSnapshotService(HelperWorkflowActor actors,HelperBookingRepository bookings,HelperMobilePresenceStore presence,
            JdbcTemplate jdbc,@Qualifier("googleMapsClock") Clock clock){this.actors=actors;this.bookings=bookings;this.presence=presence;this.jdbc=jdbc;this.clock=clock;}
    @Transactional(isolation=Isolation.REPEATABLE_READ)
    public Snapshot capture(Authentication auth,long booking){
        var actor=actors.operationalParticipant(auth,false);
        var b=bookings.owned(actor,booking,false);
        if(b.helperId()==null||!Set.of("ASSIGNED","EN_ROUTE").contains(b.status()))throw conflict("MAPS_BOOKING_STATE");
        var eligible=jdbc.queryForObject("SELECT count(*) FROM users u JOIN helper_profiles h ON h.user_id=u.id WHERE u.id=? AND u.role='HELPER' AND u.status='ACTIVE' AND h.approval_status='APPROVED'",Integer.class,b.helperId());
        if(eligible==null||eligible!=1)throw conflict("UNAUTHORIZED_ACTOR");
        int generation=jdbc.queryForObject("SELECT assignment_generation FROM bookings WHERE id=?",Integer.class,booking);
        Instant now=clock.instant();var p=presence.read(b.helperId(),now);var location=p.location();
        if(!p.online()||!HelperLocationFreshness.isFresh(location,now,mobileProperties))throw conflict("STALE_LOCATION");
        var origin=new Coordinates(location.latitude(),location.longitude());var destination=new Coordinates(b.latitude(),b.longitude());
        GoogleMapsClient.coordinates(origin);GoogleMapsClient.coordinates(destination);
        Double distance=jdbc.queryForObject("SELECT ST_Distance(ST_SetSRID(ST_MakePoint(?,?),4326)::geography,ST_SetSRID(ST_MakePoint(?,?),4326)::geography)",Double.class,origin.longitude(),origin.latitude(),destination.longitude(),destination.latitude());
        if(distance==null||!Double.isFinite(distance)||distance<0)throw conflict("MAPS_DISTANCE_UNAVAILABLE");
        return new Snapshot(actor.id(),b.helperId(),generation,b.status(),origin,destination,location.capturedAt(),location.freshUntil(),distance);
    }
    public static ApiException conflict(String code){return new ApiException(HttpStatus.CONFLICT,code,"Booking route is no longer available in the requested state");}
}
