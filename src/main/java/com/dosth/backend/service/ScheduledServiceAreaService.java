package com.dosth.backend.service;

import com.dosth.backend.common.exception.ApiException;
import com.dosth.backend.dto.HelperWorkflowDtos.ServiceAreaPreference;
import com.dosth.backend.dto.HelperWorkflowDtos.ServiceAreaView;
import java.time.Clock;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import static com.dosth.backend.repository.HelperBookingRepository.at;

/** Helper-declared future service coverage, serialized with capacity admission and reservation updates. */
@Service
@ConditionalOnProperty(name="scheduled-fulfilment.enabled",havingValue="true")
public class ScheduledServiceAreaService {
    private final JdbcTemplate jdbc;
    private final HelperMobileActor actors;
    private final Clock clock;

    public ScheduledServiceAreaService(JdbcTemplate jdbc,HelperMobileActor actors,
            @Qualifier("helperMobileClock") Clock clock) {
        this.jdbc=jdbc;this.actors=actors;this.clock=clock;
    }

    @Transactional(readOnly=true)
    public List<ServiceAreaView> read(Authentication auth) {
        long helper=actors.requireOperationalHelperReadOnly(auth);
        return list(helper);
    }

    @Transactional
    public List<ServiceAreaView> replace(Authentication auth,List<ServiceAreaPreference> areas) {
        long helper=actors.requireOperationalHelper(auth,true);
        Instant now=clock.instant();
        if(areas==null||areas.size()>100||areas.stream().anyMatch(area->!valid(area)))throw invalid();
        String json=areaJson(areas);
        boolean reservationWouldLoseCoverage=Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT EXISTS(
                    SELECT 1 FROM helper_booking_reservations r JOIN bookings b ON b.id=r.booking_id
                    WHERE r.helper_id=? AND r.released_at IS NULL AND b.booking_type='SCHEDULED'
                      AND b.status IN ('ASSIGNED','EN_ROUTE') AND b.scheduled_at>?
                      AND NOT EXISTS(
                        SELECT 1 FROM jsonb_to_recordset(?::jsonb) AS a(
                            latitude double precision,longitude double precision,radius_meters integer,
                            valid_from timestamptz,valid_until timestamptz,active boolean)
                        WHERE a.active AND a.valid_from<=b.scheduled_at
                          AND (a.valid_until IS NULL OR a.valid_until>=b.scheduled_at)
                          AND ST_DWithin(ST_SetSRID(ST_MakePoint(a.longitude,a.latitude),4326)::geography,
                              b.service_location,a.radius_meters)
                      )
                )
                """,Boolean.class,helper,at(now),json));
        if(reservationWouldLoseCoverage)throw new ApiException(HttpStatus.CONFLICT,"SERVICE_AREA_CONFLICT",
                "The replacement service areas must continue to cover every accepted future assignment");

        jdbc.update("DELETE FROM helper_service_areas WHERE helper_id=?",helper);
        for(ServiceAreaPreference area:areas)jdbc.update("""
                INSERT INTO helper_service_areas(helper_id,center,radius_meters,valid_from,valid_until,active)
                VALUES (?,ST_SetSRID(ST_MakePoint(?,?),4326)::geography,?,?,?,?)
                """,helper,area.longitude(),area.latitude(),area.radiusMeters(),at(area.validFrom()),
                area.validUntil()==null?null:at(area.validUntil()),area.active());
        return list(helper);
    }

    private List<ServiceAreaView> list(long helper) {
        return jdbc.query("""
                SELECT id,ST_Y(center::geometry) AS latitude,ST_X(center::geometry) AS longitude,
                       radius_meters,valid_from,valid_until,active
                FROM helper_service_areas WHERE helper_id=? ORDER BY id
                """,(r,n)->new ServiceAreaView(r.getLong(1),r.getDouble(2),r.getDouble(3),r.getInt(4),
                    instant(r.getObject(5,OffsetDateTime.class)),instant(r.getObject(6,OffsetDateTime.class)),r.getBoolean(7)),helper);
    }

    private boolean valid(ServiceAreaPreference area) {
        return area!=null&&area.latitude()!=null&&Double.isFinite(area.latitude())&&Math.abs(area.latitude())<=90
                &&area.longitude()!=null&&Double.isFinite(area.longitude())&&Math.abs(area.longitude())<=180
                &&area.radiusMeters()!=null&&area.radiusMeters()>=250&&area.radiusMeters()<=100000
                &&area.validFrom()!=null&&area.active()!=null
                &&(area.validUntil()==null||area.validUntil().isAfter(area.validFrom()));
    }

    private String areaJson(List<ServiceAreaPreference> areas) {
        var root=new com.fasterxml.jackson.databind.node.ArrayNode(com.fasterxml.jackson.databind.node.JsonNodeFactory.instance);
        for(ServiceAreaPreference area:areas) {
            var item=root.addObject();item.put("latitude",area.latitude());item.put("longitude",area.longitude());
            item.put("radius_meters",area.radiusMeters());item.put("valid_from",area.validFrom().toString());
            if(area.validUntil()!=null)item.put("valid_until",area.validUntil().toString());else item.putNull("valid_until");
            item.put("active",area.active());
        }
        return root.toString();
    }

    private Instant instant(OffsetDateTime value){return value==null?null:value.toInstant();}
    private ApiException invalid(){return new ApiException(HttpStatus.BAD_REQUEST,"INVALID_SERVICE_AREAS",
            "Use at most 100 service areas with valid coordinates, a radius from 250 to 100000 meters, and valid dates");}
}
