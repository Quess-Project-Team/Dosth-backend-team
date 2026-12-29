package com.dosth.backend.service;

import com.dosth.backend.config.ScheduledFulfilmentProperties;
import com.dosth.backend.config.HelperWorkflowProperties;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.*;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import static com.dosth.backend.repository.HelperBookingRepository.at;

/** Calculates eligible future supply from declared areas, category, windows and durable reservations. */
@Service
@ConditionalOnProperty(name="scheduled-fulfilment.enabled",havingValue="true")
public class ScheduledCapacityEstimator {
    public record Estimate(int eligibleHelpers, int reservableHelpers, String confidence, List<Long> eligibleHelperIds,
            Instant serviceStart, Instant occupiedEnd) {}

    private final JdbcTemplate jdbc;
    private final HelperEligibilityService eligibility;
    private final ScheduledFulfilmentProperties policy;
    private final HelperWorkflowProperties helperPolicy;
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    private ScheduledAvailabilityProtection scheduledProtection;

    public ScheduledCapacityEstimator(JdbcTemplate jdbc, HelperEligibilityService eligibility,
            ScheduledFulfilmentProperties policy, HelperWorkflowProperties helperPolicy) {
        this.jdbc = jdbc;
        this.eligibility = eligibility;
        this.policy = policy;
        this.helperPolicy = helperPolicy;
    }

    @Transactional(readOnly=true)
    public Estimate estimate(long categoryId, double latitude, double longitude, Instant serviceStart,
            BigDecimal estimatedHours, Instant now, Long excludedBookingId) {
        if (categoryId <= 0 || !Double.isFinite(latitude) || Math.abs(latitude) > 90
                || !Double.isFinite(longitude) || Math.abs(longitude) > 180 || serviceStart == null
                || estimatedHours == null || estimatedHours.signum() <= 0 || now == null) {
            throw new IllegalArgumentException("Invalid scheduled capacity request");
        }
        long serviceSeconds = estimatedHours.multiply(BigDecimal.valueOf(3600))
                .setScale(0, java.math.RoundingMode.CEILING).longValueExact();
        long occupiedSeconds = serviceSeconds + helperPolicy.travelBuffer().toSeconds();
        Instant occupiedEnd = serviceStart.plusSeconds(occupiedSeconds);
        List<Object> args = new ArrayList<>();
        args.add(categoryId); args.add(at(serviceStart)); args.add(at(serviceStart));
        args.add(longitude); args.add(latitude); args.add(at(serviceStart)); args.add(at(occupiedEnd));
        args.add(excludedBookingId); args.add(excludedBookingId);
        args.add(at(occupiedEnd)); args.add(at(serviceStart)); args.add(at(occupiedEnd));
        args.add(helperPolicy.travelBuffer().toSeconds()); args.add(at(serviceStart));
        List<Long> candidates = jdbc.query("""
                SELECT DISTINCT h.user_id
                FROM helper_profiles h JOIN users u ON u.id=h.user_id
                JOIN helper_categories hc ON hc.helper_id=h.user_id
                JOIN categories c ON c.id=hc.category_id
                JOIN helper_service_areas a ON a.helper_id=h.user_id AND a.active
                WHERE hc.category_id=? AND c.active AND u.role='HELPER' AND u.status='ACTIVE'
                  AND h.approval_status='APPROVED'
                  AND a.valid_from<=? AND (a.valid_until IS NULL OR a.valid_until>=?)
                  AND ST_DWithin(a.center,ST_SetSRID(ST_MakePoint(?,?),4326)::geography,a.radius_meters)
                  AND (NOT EXISTS(SELECT 1 FROM helper_scheduling_preferences p WHERE p.helper_id=h.user_id AND p.availability_configured)
                       OR EXISTS(SELECT 1 FROM helper_availability_windows w WHERE w.helper_id=h.user_id AND w.starts_at<=? AND w.ends_at>=?))
                  AND NOT EXISTS(SELECT 1 FROM helper_booking_reservations r WHERE r.helper_id=h.user_id AND r.released_at IS NULL
                       AND (?::bigint IS NULL OR r.booking_id<>?) AND r.occupied_start<? AND r.occupied_end>?)
                  AND NOT EXISTS(SELECT 1 FROM bookings x WHERE x.helper_id=h.user_id AND x.status IN ('ASSIGNED','EN_ROUTE','STARTED')
                       AND NOT EXISTS(SELECT 1 FROM helper_booking_reservations r WHERE r.booking_id=x.id AND r.released_at IS NULL)
                       AND (x.status='STARTED' OR (COALESCE(x.scheduled_at,x.assigned_at,x.created_at)<? AND
                           COALESCE(x.scheduled_at,x.assigned_at,x.created_at)+(x.estimated_hours*3600+?)*interval '1 second'>?)))
                ORDER BY h.user_id
                """, (r,n)->r.getLong(1), args.toArray());
        if(scheduledProtection!=null) candidates=new ArrayList<>(scheduledProtection.available(candidates,
                excludedBookingId,serviceStart,serviceStart.plusSeconds(serviceSeconds)));
        var states = eligibility.checkAll(candidates);
        int eligible = (int)candidates.stream().filter(id -> states.get(id) != null && states.get(id).eligible()).count();
        int reservable = ScheduledCapacityPolicy.reservableHelpers(eligible, policy.capacitySafetyBuffer());
        List<Long> eligibleIds = candidates.stream()
                .filter(id -> states.get(id) != null && states.get(id).eligible()).toList();
        return new Estimate(eligible, reservable, ScheduledCapacityPolicy.confidence(eligible), eligibleIds,
                serviceStart, occupiedEnd);
    }

}
