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
        List<Candidate> found=new ArrayList<>();
        for(long id:ids){
            if(excluded.contains(id)||!eligibility.check(id).eligible())continue;
            var state=presence.read(id,now);var location=state.location();
            if(!state.online()||location==null||!location.freshUntil().isAfter(now))continue;
            var distances=jdbc.query("""
                SELECT ST_Distance(point,target) FROM
                (SELECT ST_SetSRID(ST_MakePoint(?,?),4326)::geography point,
                        ST_SetSRID(ST_MakePoint(?,?),4326)::geography target) p
                WHERE ST_DWithin(point,target,?)
                """,(r,n)->r.getDouble(1),location.longitude(),location.latitude(),longitude,latitude,radius);
            if(distances.isEmpty())continue;
            found.add(jdbc.queryForObject("SELECT rating_average,rating_count,acceptance_rate FROM helper_profiles WHERE user_id=?",
                (r,n)->new Candidate(id,distances.getFirst(),r.getInt(2)>0?r.getBigDecimal(1):null,r.getInt(2),r.getBigDecimal(3)),id));
        }
        // Explicit lexicographic policy: actual geographic distance, then stored reputation, then stable identity. No invented ETA.
        return found.stream().sorted(Comparator.comparingDouble(Candidate::distanceMeters)
                .thenComparing(Candidate::rating,Comparator.nullsLast(Comparator.reverseOrder()))
                .thenComparing(Candidate::acceptanceRate,Comparator.reverseOrder()).thenComparingLong(Candidate::helperId)).limit(limit).toList();
    }
}
