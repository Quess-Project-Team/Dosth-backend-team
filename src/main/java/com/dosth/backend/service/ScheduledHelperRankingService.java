package com.dosth.backend.service;

import com.dosth.backend.config.ScheduledFulfilmentProperties;
import com.dosth.backend.config.HelperWorkflowProperties;
import com.dosth.backend.dto.HelperWorkflowDtos.Booking;
import java.time.Instant;
import java.util.*;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@ConditionalOnProperty(name="scheduled-fulfilment.enabled",havingValue="true")
public class ScheduledHelperRankingService {
    private final JdbcTemplate jdbc;
    private final ScheduledFulfilmentProperties policy;
    private final HelperWorkflowProperties helperPolicy;

    public ScheduledHelperRankingService(JdbcTemplate jdbc, ScheduledFulfilmentProperties policy,
            HelperWorkflowProperties helperPolicy) {
        this.jdbc=jdbc; this.policy=policy; this.helperPolicy=helperPolicy;
    }

    @Transactional(readOnly=true)
    public List<ScheduledHelperRanker.Ranked> rank(List<Long> helperIds, Booking booking) {
        if (helperIds==null||helperIds.isEmpty()) return List.of();
        if (helperIds.size()>250) throw new IllegalArgumentException("Scheduled ranking batch exceeds 250 Helpers");
        String values=String.join(",",Collections.nCopies(helperIds.size(),"(?::bigint)"));
        java.time.Instant end=booking.scheduledAt().plusSeconds(booking.estimatedHours()
                .multiply(java.math.BigDecimal.valueOf(3600)).setScale(0,java.math.RoundingMode.CEILING).longValueExact())
                .plus(helperPolicy.travelBuffer());
        List<Object> args=new ArrayList<>(helperIds);
        args.add(com.dosth.backend.repository.HelperBookingRepository.at(booking.scheduledAt()));
        args.add(com.dosth.backend.repository.HelperBookingRepository.at(end));
        List<ScheduledHelperRanker.Evidence> evidence=jdbc.query("""
                WITH candidates(helper_id) AS (VALUES %s),
                ratings AS (
                    SELECT r.to_user_id helper_id,count(*) verified_count,avg(r.score)::numeric average_score
                    FROM ratings r JOIN bookings rated_booking ON rated_booking.id=r.booking_id
                    JOIN candidates candidate ON candidate.helper_id=r.to_user_id
                    WHERE NOT r.is_hidden AND r.from_user_id=rated_booking.customer_id AND rated_booking.helper_id=r.to_user_id
                    GROUP BY r.to_user_id
                ),
                offers AS (
                    SELECT o.helper_id,count(*) decided_count,
                        100.0*count(*) FILTER(WHERE o.status='ACCEPTED')/NULLIF(count(*),0) acceptance_percent
                    FROM helper_job_offers o JOIN candidates candidate ON candidate.helper_id=o.helper_id
                    WHERE o.status IN ('ACCEPTED','REJECTED','EXPIRED') GROUP BY o.helper_id
                )
                SELECT candidate.helper_id,
                    EXISTS(SELECT 1 FROM helper_scheduling_preferences p WHERE p.helper_id=candidate.helper_id AND p.availability_configured
                        AND EXISTS(SELECT 1 FROM helper_availability_windows w WHERE w.helper_id=candidate.helper_id
                            AND w.starts_at<=? AND w.ends_at>=?)) configured,
                    ratings.average_score,COALESCE(ratings.verified_count,0) verified_count,
                    offers.acceptance_percent,COALESCE(offers.decided_count,0) decided_count
                FROM candidates candidate LEFT JOIN ratings ON ratings.helper_id=candidate.helper_id
                LEFT JOIN offers ON offers.helper_id=candidate.helper_id
                ORDER BY candidate.helper_id
                """.formatted(values),(r,n)->new ScheduledHelperRanker.Evidence(r.getLong(1),r.getBoolean(2),r.getBigDecimal(3),
                        r.getLong(4),r.getBigDecimal(5),r.getLong(6)),args.toArray());
        return ScheduledHelperRanker.rank(evidence,policy);
    }
}
