package com.dosth.backend.service;

import com.dosth.backend.common.exception.ApiException;
import com.dosth.backend.config.HelperMobileProperties;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.*;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Geographic/eligibility primitive. Callers supply explicit policy; it never creates or assigns jobs. */
@Service
public class HelperNearbyService {
    public record Candidate(long helperId,double distanceMeters,BigDecimal rating,int ratingCount,BigDecimal acceptanceRate) {}
    private record Position(long helperId,double latitude,double longitude) {}
    private static final int SPATIAL_BATCH_SIZE = 250;
    private final JdbcTemplate jdbc;
    private final HelperEligibilityService eligibility;
    private final HelperMobilePresenceStore presence;
    private final HelperMobileProperties properties;
    private final Clock clock;
    public HelperNearbyService(JdbcTemplate jdbc,HelperEligibilityService eligibility,HelperMobilePresenceStore presence,
            HelperMobileProperties properties,@Qualifier("helperMobileClock") Clock clock){
        this.jdbc=jdbc;this.eligibility=eligibility;this.presence=presence;this.properties=properties;this.clock=clock;
    }
    @Transactional
    public List<Candidate> search(long category,double latitude,double longitude,double radius,int limit,Set<Long> excluded){
        if(category<=0||!Double.isFinite(latitude)||Math.abs(latitude)>90||!Double.isFinite(longitude)||Math.abs(longitude)>180
                ||!Double.isFinite(radius)||radius<=0||radius>100_000||limit<1||limit>100)throw new ApiException(HttpStatus.BAD_REQUEST,"INVALID_MATCHING_QUERY","Invalid geographic query");
        Instant now=clock.instant();
        // Persisted freshness supplies a shortlist. Final distance/radius use fresh Redis coordinates in PostGIS.
        var ids=jdbc.query("""
            SELECT h.user_id FROM helper_profiles h JOIN users u ON u.id=h.user_id
            JOIN helper_categories hc ON hc.helper_id=h.user_id JOIN categories c ON c.id=hc.category_id
            JOIN helper_locations l ON l.helper_id=h.user_id
            WHERE hc.category_id=? AND c.active AND u.status='ACTIVE' AND u.role='HELPER' AND h.approval_status='APPROVED'
            AND l.updated_at>=? ORDER BY h.user_id
            """,(r,n)->r.getLong(1),category,now.minus(properties.locationMaxAge()).atOffset(ZoneOffset.UTC));
        List<Position> positions=new ArrayList<>();
        for(long id:ids){
            if(excluded.contains(id)||!eligibility.check(id).eligible())continue;
            var state=presence.read(id,now);var location=state.location();
            if(!state.online()||location==null||!location.freshUntil().isAfter(now))continue;
            positions.add(new Position(id,location.latitude(),location.longitude()));
        }
        List<Candidate> found=new ArrayList<>();
        // Bound statement size, not the candidate population. Every eligible fresh Redis position is evaluated.
        for(int offset=0;offset<positions.size();offset+=SPATIAL_BATCH_SIZE){
            var batch=positions.subList(offset,Math.min(positions.size(),offset+SPATIAL_BATCH_SIZE));
            String values=String.join(",",Collections.nCopies(batch.size(),"(?::bigint,?::double precision,?::double precision)"));
            List<Object> parameters=new ArrayList<>(batch.size()*3+3);
            for(var position:batch){parameters.add(position.helperId());parameters.add(position.longitude());parameters.add(position.latitude());}
            parameters.add(longitude);parameters.add(latitude);parameters.add(radius);
            found.addAll(jdbc.query("""
                WITH coordinates(helper_id,longitude,latitude) AS (VALUES %s),
                positions AS (SELECT helper_id,ST_SetSRID(ST_MakePoint(longitude,latitude),4326)::geography point FROM coordinates),
                target AS (SELECT ST_SetSRID(ST_MakePoint(?,?),4326)::geography point)
                SELECT h.user_id,ST_Distance(p.point,t.point),h.rating_average,h.rating_count,h.acceptance_rate
                FROM positions p JOIN helper_profiles h ON h.user_id=p.helper_id CROSS JOIN target t
                WHERE ST_DWithin(p.point,t.point,?)
                """.formatted(values),(r,n)->new Candidate(r.getLong(1),r.getDouble(2),
                    r.getInt(4)>0?r.getBigDecimal(3):null,r.getInt(4),r.getBigDecimal(5)),parameters.toArray()));
        }
        // Explicit lexicographic policy: actual geographic distance, then stored reputation, then stable identity. No invented ETA.
        return found.stream().sorted(Comparator.comparingDouble(Candidate::distanceMeters)
                .thenComparing(Candidate::rating,Comparator.nullsLast(Comparator.reverseOrder()))
                .thenComparing(Candidate::acceptanceRate,Comparator.reverseOrder()).thenComparingLong(Candidate::helperId)).limit(limit).toList();
    }
}
