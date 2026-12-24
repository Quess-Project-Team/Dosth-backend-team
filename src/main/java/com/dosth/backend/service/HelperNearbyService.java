package com.dosth.backend.service;

import com.dosth.backend.common.exception.ApiException;
import com.dosth.backend.config.HelperMobileProperties;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.*;
import java.util.function.Function;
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
    private static final Comparator<Candidate> RANKING = Comparator.comparingDouble(Candidate::distanceMeters)
        .thenComparing(Candidate::rating,Comparator.nullsLast(Comparator.reverseOrder()))
        .thenComparing(Candidate::acceptanceRate,Comparator.reverseOrder()).thenComparingLong(Candidate::helperId);
    private final JdbcTemplate jdbc;
    private final HelperEligibilityService eligibility;
    private final HelperMobilePresenceStore presence;
    private final HelperMobileProperties properties;
    private final Clock clock;
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    private HelperDispatchDiagnostics diagnostics;
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    private com.dosth.backend.config.HelperWorkflowProperties workflowPolicy;
    public HelperNearbyService(JdbcTemplate jdbc,HelperEligibilityService eligibility,HelperMobilePresenceStore presence,
            HelperMobileProperties properties,@Qualifier("helperMobileClock") Clock clock){
        this.jdbc=jdbc;this.eligibility=eligibility;this.presence=presence;this.properties=properties;this.clock=clock;
    }
    public record CandidatePage(List<Candidate> candidates,long cursor){}
    /** One bounded keyset page. Final radius uses fresh Redis coordinates, as in ranked matching. */
    @Transactional public CandidatePage page(long booking,long category,double latitude,double longitude,double radius,
            long after,long upper,int size,Function<List<Long>,Set<Long>> available){
        if(size<1||size>250||after<0||upper<after||!Double.isFinite(radius)||radius<=0||radius>100_000
                ||!Double.isFinite(latitude)||Math.abs(latitude)>90||!Double.isFinite(longitude)||Math.abs(longitude)>180)
            throw new ApiException(HttpStatus.BAD_REQUEST,"INVALID_MATCHING_QUERY","Invalid fan-out page");
        Instant now=clock.instant();long began=System.nanoTime();Map<String,Long> counts=new TreeMap<>();
        String exclusions=workflowPolicy!=null&&workflowPolicy.lifecycle().enabled()?
            " AND o.assignment_generation=(SELECT assignment_generation FROM bookings WHERE id="+booking+")":"";
        String cancelling=workflowPolicy!=null&&workflowPolicy.lifecycle().enabled()?
            " AND NOT EXISTS(SELECT 1 FROM booking_assignment_history x WHERE x.booking_id="+booking+" AND x.helper_id=h.user_id AND x.status='CANCELLED')":"";
        var ids=jdbc.query("""
            SELECT h.user_id FROM helper_profiles h JOIN users u ON u.id=h.user_id
            JOIN helper_categories hc ON hc.helper_id=h.user_id JOIN categories c ON c.id=hc.category_id
            JOIN helper_locations l ON l.helper_id=h.user_id
            WHERE hc.category_id=? AND c.active AND u.role='HELPER' AND u.status='ACTIVE' AND h.approval_status='APPROVED'
              AND l.updated_at>=? AND h.user_id>? AND h.user_id<=?
              AND NOT EXISTS(SELECT 1 FROM helper_job_offers o WHERE o.booking_id=? AND o.helper_id=h.user_id %s) %s
            ORDER BY h.user_id LIMIT ?
            """.formatted(exclusions,cancelling),(r,n)->r.getLong(1),category,now.minus(properties.locationMaxAge()).atOffset(ZoneOffset.UTC),after,upper,booking,size);
        long cursor=ids.size()<size?upper:ids.getLast();
        List<Position> positions=new ArrayList<>();
        for(long id:ids){
            var eligible=eligibility.check(id);
            if(!eligible.eligible()){for(String reason:eligible.reasons())counts.merge(reason.toLowerCase(Locale.ROOT),1L,Long::sum);continue;}
            var state=presence.read(id,now);var location=state.location();
            if(!state.online()){counts.merge("presence_expired_or_missing",1L,Long::sum);continue;}
            if(!HelperLocationFreshness.isFresh(location,now,properties)){counts.merge("location_missing_or_stale",1L,Long::sum);continue;}
            positions.add(new Position(id,location.latitude(),location.longitude()));
        }
        if(positions.isEmpty()){pageDiagnostics(counts,began,0);return new CandidatePage(List.of(),cursor);}
        List<Object> args=new ArrayList<>();
        for(var p:positions){args.add(p.helperId());args.add(p.longitude());args.add(p.latitude());}
        args.add(longitude);args.add(latitude);args.add(radius);
        String values=String.join(",",Collections.nCopies(positions.size(),"(?::bigint,?::double precision,?::double precision)"));
        var found=jdbc.query("""
            WITH coordinates(helper_id,longitude,latitude) AS (VALUES %s),
            positions AS (SELECT helper_id,ST_SetSRID(ST_MakePoint(longitude,latitude),4326)::geography point FROM coordinates),
            target AS (SELECT ST_SetSRID(ST_MakePoint(?,?),4326)::geography point)
            SELECT h.user_id,ST_Distance(p.point,t.point),h.rating_average,h.rating_count,h.acceptance_rate
            FROM positions p JOIN helper_profiles h ON h.user_id=p.helper_id CROSS JOIN target t
            WHERE ST_DWithin(p.point,t.point,?)
            """.formatted(values),(r,n)->new Candidate(r.getLong(1),r.getDouble(2),r.getInt(4)>0?r.getBigDecimal(3):null,r.getInt(4),r.getBigDecimal(5)),args.toArray());
        var allowed=found.isEmpty()?Set.<Long>of():available.apply(found.stream().map(Candidate::helperId).toList());
        var selected=found.stream().filter(c->allowed.contains(c.helperId())).sorted(RANKING).toList();
        counts.put("outside_radius",(long)positions.size()-found.size());
        counts.put("active_job_or_schedule_conflict",(long)found.size()-selected.size());
        pageDiagnostics(counts,began,selected.size());return new CandidatePage(selected,cursor);
    }
    private void pageDiagnostics(Map<String,Long> counts,long began,int selected){
        counts.put("selected",(long)selected);if(diagnostics!=null)diagnostics.discovery(Map.copyOf(counts),java.time.Duration.ofNanos(System.nanoTime()-began));
    }

    @Transactional
    public List<Candidate> search(long category,double latitude,double longitude,double radius,int limit,Set<Long> excluded){
        return search(category,latitude,longitude,radius,limit,excluded,Set::copyOf);
    }
    /** Filters operational availability before retaining the globally ranked dispatch batch. */
    @Transactional
    public List<Candidate> search(long category,double latitude,double longitude,double radius,int limit,Set<Long> excluded,
            Function<List<Long>,Set<Long>> available){
        if(category<=0||!Double.isFinite(latitude)||Math.abs(latitude)>90||!Double.isFinite(longitude)||Math.abs(longitude)>180
                ||!Double.isFinite(radius)||radius<=0||radius>100_000||limit<1||limit>100)throw new ApiException(HttpStatus.BAD_REQUEST,"INVALID_MATCHING_QUERY","Invalid geographic query");
        Instant now=clock.instant();
        long began=System.nanoTime();
        Map<String,Long> counts=new java.util.TreeMap<>();
        // Persisted freshness supplies a shortlist. Final distance/radius use fresh Redis coordinates in PostGIS.
        // A finite keyset scan bounds each read and excludes Helpers inserted after discovery began.
        long upper=jdbc.queryForObject("SELECT COALESCE(max(user_id),0) FROM helper_profiles",Long.class);
        long after=0;
        var best=new PriorityQueue<Candidate>(limit,RANKING.reversed());
        while(after<upper){
            var ids=jdbc.query("""
                SELECT h.user_id FROM helper_profiles h JOIN users u ON u.id=h.user_id
                JOIN helper_categories hc ON hc.helper_id=h.user_id JOIN categories c ON c.id=hc.category_id
                JOIN helper_locations l ON l.helper_id=h.user_id
                WHERE hc.category_id=? AND c.active AND u.status='ACTIVE' AND u.role='HELPER' AND h.approval_status='APPROVED'
                AND l.updated_at>=? AND h.user_id>? AND h.user_id<=? ORDER BY h.user_id LIMIT ?
                """,(r,n)->r.getLong(1),category,now.minus(properties.locationMaxAge()).atOffset(ZoneOffset.UTC),after,upper,SPATIAL_BATCH_SIZE);
            if(ids.isEmpty())break;
            after=ids.getLast();
            List<Position> positions=new ArrayList<>();
            for(long id:ids){
                if(excluded.contains(id)){counts.merge("previous_offer",1L,Long::sum);continue;}
                var eligible=eligibility.check(id);
                if(!eligible.eligible()){for(String reason:eligible.reasons())counts.merge(reason.toLowerCase(java.util.Locale.ROOT),1L,Long::sum);continue;}
                var state=presence.read(id,now);var location=state.location();
                if(!state.online()){counts.merge("presence_expired_or_missing",1L,Long::sum);continue;}
                if(!HelperLocationFreshness.isFresh(location,now,properties)){counts.merge("location_missing_or_stale",1L,Long::sum);continue;}
                positions.add(new Position(id,location.latitude(),location.longitude()));
            }
            // Keep PR #21's batched PostGIS/reputation lookup without materializing all positions/results.
            if(!positions.isEmpty()){
                var batch=positions;
                String values=String.join(",",Collections.nCopies(batch.size(),"(?::bigint,?::double precision,?::double precision)"));
                List<Object> parameters=new ArrayList<>(batch.size()*3+3);
                for(var position:batch){parameters.add(position.helperId());parameters.add(position.longitude());parameters.add(position.latitude());}
                parameters.add(longitude);parameters.add(latitude);parameters.add(radius);
                var found=jdbc.query("""
                    WITH coordinates(helper_id,longitude,latitude) AS (VALUES %s),
                    positions AS (SELECT helper_id,ST_SetSRID(ST_MakePoint(longitude,latitude),4326)::geography point FROM coordinates),
                    target AS (SELECT ST_SetSRID(ST_MakePoint(?,?),4326)::geography point)
                    SELECT h.user_id,ST_Distance(p.point,t.point),h.rating_average,h.rating_count,h.acceptance_rate
                    FROM positions p JOIN helper_profiles h ON h.user_id=p.helper_id CROSS JOIN target t
                    WHERE ST_DWithin(p.point,t.point,?)
                    """.formatted(values),(r,n)->new Candidate(r.getLong(1),r.getDouble(2),
                        r.getInt(4)>0?r.getBigDecimal(3):null,r.getInt(4),r.getBigDecimal(5)),parameters.toArray());
                var competitive=found.stream().filter(c->best.size()<limit||RANKING.compare(c,best.peek())<0).toList();
                counts.merge("outside_radius",(long)batch.size()-found.size(),Long::sum);
                var availableIds=competitive.isEmpty()?Set.<Long>of():available.apply(competitive.stream().map(Candidate::helperId).toList());
                counts.merge("active_job_or_schedule_conflict",(long)competitive.size()-availableIds.size(),Long::sum);
                for(var candidate:competitive){
                    if(!availableIds.contains(candidate.helperId()))continue;
                    if(best.size()<limit)best.add(candidate);
                    else if(RANKING.compare(candidate,best.peek())<0){best.poll();best.add(candidate);}
                }
            }
        }
        // Explicit lexicographic policy: actual geographic distance, then stored reputation, then stable identity. No invented ETA.
        counts.put("selected",(long)best.size());
        if(diagnostics!=null)diagnostics.discovery(Map.copyOf(counts),java.time.Duration.ofNanos(System.nanoTime()-began));
        return best.stream().sorted(RANKING).toList();
    }
}
