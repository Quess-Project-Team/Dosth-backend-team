package com.dosth.backend.service;

import com.dosth.backend.dto.MapsDtos.*;
import java.time.Clock;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;

@Service
public class BookingRouteService {
    private final BookingRouteSnapshotService snapshots; private final GoogleMapsClient google; private final Clock clock;
    public BookingRouteService(BookingRouteSnapshotService snapshots,GoogleMapsClient google,@Qualifier("googleMapsClock") Clock clock){this.snapshots=snapshots;this.google=google;this.clock=clock;}
    public BookingRoute route(Authentication auth,long booking){
        MapsService.outsideTransaction();
        var before=snapshots.capture(auth,booking);RoadRoute road=null;String reason=null;
        try{road=google.route(before.user(),before.origin(),before.destination());}
        catch(MapsProviderException unavailable){reason=unavailable.reason().name();}
        var after=snapshots.capture(auth,booking);
        if(before.user()!=after.user()||before.helper()!=after.helper()||before.generation()!=after.generation()
                ||!before.state().equals(after.state())||!before.destination().equals(after.destination()))throw BookingRouteSnapshotService.conflict("ASSIGNMENT_CHANGED");
        if(!before.capturedAt().equals(after.capturedAt())||!before.origin().equals(after.origin())||!before.freshUntil().isAfter(clock.instant()))throw BookingRouteSnapshotService.conflict("STALE_LOCATION");
        return road==null?new BookingRoute("POSTGIS","STRAIGHT_LINE",after.directMeters(),null,null,after.generation(),true,clock.instant(),reason)
                :new BookingRoute("GOOGLE","ROAD",road.distanceMeters(),road.durationSeconds(),road.encodedPolyline(),after.generation(),true,clock.instant(),null);
    }
}
