package com.dosth.backend.dynamic;

import com.dosth.backend.common.exception.ApiException;
import com.dosth.backend.config.HelperMobileProperties;
import com.dosth.backend.config.HelperWorkflowProperties;
import com.dosth.backend.service.HelperEligibilityService;
import com.dosth.backend.service.HelperLocationFreshness;
import com.dosth.backend.service.HelperMobilePresenceStore;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/** Shared server-side checks for quotation, discovery and reconfirming an instant direct assignment. */
@Service
public class DirectBookingEligibility {
    public record LiveCandidate(long helperId, double latitude, double longitude) {}
    public record CandidateDecision(long helperId, boolean taskEligible, boolean covered,
            boolean busy, double distanceMeters) {}

    private final JdbcTemplate jdbc;
    private final HelperEligibilityService helpers;
    private final HelperMobilePresenceStore presence;
    private final HelperMobileProperties mobile;
    private final HelperWorkflowProperties workflow;
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    private com.dosth.backend.service.ScheduledAvailabilityProtection scheduledProtection;

    public DirectBookingEligibility(JdbcTemplate jdbc, HelperEligibilityService helpers,
            HelperMobilePresenceStore presence, HelperMobileProperties mobile,
            HelperWorkflowProperties workflow) {
        this.jdbc = jdbc; this.helpers = helpers; this.presence = presence;
        this.mobile = mobile; this.workflow = workflow;
    }

    public void requireEligible(long helperId, long categoryId, long taskId, long configurationId,
            BigDecimal latitude, BigDecimal longitude, BigDecimal durationHours, Instant now) {
        requireEligible(helperId, categoryId, taskId, Long.valueOf(configurationId), latitude, longitude, durationHours, now);
    }

    public void requireEligible(long helperId, long categoryId, long taskId, Long configurationId,
            BigDecimal latitude, BigDecimal longitude, BigDecimal durationHours, Instant now) {
        if (helperId <= 0) throw bad("INVALID_SELECTED_HELPER", "A positive selectedHelperId is required");
        requireDirectBookingEnabled();
        var helper = helpers.check(helperId);
        if (!helper.eligible()) throw new ApiException(HttpStatus.CONFLICT, "DIRECT_HELPER_INELIGIBLE",
                "The selected helper does not meet current account and KYC requirements");

        boolean taskEligible;
        if (configurationId != null) {
            taskEligible = Boolean.TRUE.equals(jdbc.queryForObject("""
                    SELECT EXISTS(
                        SELECT 1 FROM helper_categories hc
                        JOIN helper_profiles hp ON hp.user_id=hc.helper_id
                        JOIN users u ON u.id=hp.user_id
                        JOIN categories c ON c.id=hc.category_id AND c.active
                        JOIN tasks t ON t.category_id=c.id AND t.active
                        JOIN service_configurations sc ON sc.task_id=t.id AND sc.active
                        JOIN service_configuration_revisions r ON r.id=sc.published_revision_id
                            AND r.configuration_id=sc.id AND r.state='PUBLISHED' AND r.supports_instant
                            AND (r.effective_from IS NULL OR r.effective_from<=?::timestamptz)
                            AND (r.effective_until IS NULL OR r.effective_until>?::timestamptz)
                        WHERE hc.helper_id=? AND c.id=? AND t.id=? AND sc.id=?
                          AND u.role='HELPER' AND u.status='ACTIVE' AND hp.approval_status='APPROVED'
                    )
                    """, Boolean.class, now.toString(), now.toString(), helperId, categoryId, taskId, configurationId));
        } else {
            taskEligible = Boolean.TRUE.equals(jdbc.queryForObject("""
                    SELECT EXISTS(
                        SELECT 1 FROM helper_categories hc
                        JOIN helper_profiles hp ON hp.user_id=hc.helper_id
                        JOIN users u ON u.id=hp.user_id
                        JOIN categories c ON c.id=hc.category_id AND c.active
                        JOIN tasks t ON t.category_id=c.id AND t.active
                        WHERE hc.helper_id=? AND c.id=? AND t.id=?
                          AND u.role='HELPER' AND u.status='ACTIVE' AND hp.approval_status='APPROVED'
                          AND NOT EXISTS(
                              SELECT 1 FROM service_configurations sc
                              JOIN service_configuration_revisions r ON r.id=sc.published_revision_id
                                  AND r.configuration_id=sc.id AND r.state='PUBLISHED'
                                  AND (r.effective_from IS NULL OR r.effective_from<=?::timestamptz)
                                  AND (r.effective_until IS NULL OR r.effective_until>?::timestamptz)
                              WHERE sc.task_id=t.id AND sc.active
                          )
                    )
                    """, Boolean.class, helperId, categoryId, taskId, now.toString(), now.toString()));
        }
        if (!taskEligible) throw new ApiException(HttpStatus.CONFLICT, "DIRECT_TASK_NOT_ELIGIBLE",
                configurationId != null
                        ? "The selected helper is not authorized for this currently published task"
                        : "The selected helper is not authorized for this task under fallback direct booking");

        var current = presence.read(helperId, now);
        var location = current.location();
        if (!current.online()) throw new ApiException(HttpStatus.CONFLICT, "HELPER_OFFLINE",
                "The selected helper is offline");
        if (!HelperLocationFreshness.isFresh(location, now, mobile)) {
            throw new ApiException(HttpStatus.CONFLICT, "HELPER_LOCATION_STALE",
                    "The selected helper needs a fresh GPS location");
        }

        if (!isWithinCoverage(location.latitude(), location.longitude(), latitude, longitude)) {
            throw new ApiException(HttpStatus.CONFLICT, "HELPER_OUT_OF_COVERAGE",
                    "The selected helper is outside the configured service coverage");
        }

        long durationSeconds = durationHours.multiply(BigDecimal.valueOf(3600))
                .setScale(0, RoundingMode.CEILING).longValueExact();
        Instant serviceEnd = now.plusSeconds(durationSeconds);
        Instant end = serviceEnd.plus(workflow.travelBuffer());
        if (hasBusyConflict(helperId, now, end)
                || scheduledProtection != null
                        && !scheduledProtection.available(helperId, null, now, serviceEnd)) {
            throw new ApiException(HttpStatus.CONFLICT, "HELPER_UNAVAILABLE",
                    "The selected helper has a conflicting booking or reservation");
        }
    }

    /** Evaluates whether the live helper coordinates are within configured coverage radius of target coordinates. */
    public boolean isWithinCoverage(double helperLatitude, double helperLongitude,
            BigDecimal targetLatitude, BigDecimal targetLongitude) {
        return Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT ST_DWithin(
                    ST_SetSRID(ST_MakePoint(?,?),4326)::geography,
                    ST_SetSRID(ST_MakePoint(?,?),4326)::geography, ?)
                """, Boolean.class, helperLongitude, helperLatitude,
                targetLongitude.doubleValue(), targetLatitude.doubleValue(), workflow.radiusMeters()));
    }

    /** Evaluates whether the helper has an active booking or unreleased reservation overlapping [start, end). */
    public boolean hasBusyConflict(long helperId, Instant start, Instant end) {
        return Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT EXISTS(
                    SELECT 1 FROM bookings b WHERE b.helper_id=?
                      AND b.status IN ('ASSIGNED','EN_ROUTE','STARTED')
                      AND (b.status='STARTED' OR COALESCE(b.scheduled_at,b.assigned_at,b.created_at)<=?::timestamptz)
                ) OR EXISTS(
                    SELECT 1 FROM helper_booking_reservations r WHERE r.helper_id=?
                      AND r.released_at IS NULL AND r.occupied_start<?::timestamptz
                      AND r.occupied_end>?::timestamptz
                )
                """, Boolean.class, helperId, start.toString(), helperId, end.toString(), start.toString()));
    }

    /** Fails closed when direct dispatch has not been explicitly enabled and approved. */
    public void requireDirectBookingEnabled() { requirePolicy(); }

    /**
     * Bounded set-based discovery check without a Service Configuration prerequisite.
     * Direct quote, confirmation and dispatch retain the stricter requireEligible check.
     */
    public List<CandidateDecision> evaluateDiscoveryCandidates(Collection<LiveCandidate> candidates,
            long categoryId, long taskId, BigDecimal latitude, BigDecimal longitude, Instant now) {
        requirePolicy();
        if (candidates == null || candidates.isEmpty()) return List.of();
        if (candidates.size() > 250) throw new IllegalArgumentException("Discovery eligibility batch exceeds 250 Helpers");
        if (categoryId <= 0 || taskId <= 0 || latitude == null || longitude == null
                || latitude.abs().compareTo(new BigDecimal("90")) > 0
                || longitude.abs().compareTo(new BigDecimal("180")) > 0) throw bad("INVALID_SERVICE_LOCATION", "A valid service and location are required");
        Instant end = now.plusSeconds(1);

        List<LiveCandidate> valid = new ArrayList<>();
        for (LiveCandidate candidate : candidates) {
            if (candidate == null || candidate.helperId() <= 0 || !Double.isFinite(candidate.latitude())
                    || Math.abs(candidate.latitude()) > 90 || !Double.isFinite(candidate.longitude())
                    || Math.abs(candidate.longitude()) > 180) continue;
            valid.add(candidate);
        }
        if (valid.isEmpty()) return List.of();

        String values = String.join(",", java.util.Collections.nCopies(valid.size(), "(?::bigint,?::double precision,?::double precision)"));
        List<Object> args = new ArrayList<>(valid.size() * 3 + 8);
        for (LiveCandidate candidate : valid) {
            args.add(candidate.helperId()); args.add(candidate.longitude()); args.add(candidate.latitude());
        }
        args.add(longitude.doubleValue()); args.add(latitude.doubleValue());
        args.add(categoryId); args.add(taskId);
        args.add(workflow.radiusMeters()); args.add(now.toString()); args.add(end.toString()); args.add(now.toString());

        return jdbc.query("""
            WITH candidates(helper_id,longitude,latitude) AS (VALUES %s),
            target AS (SELECT ST_SetSRID(ST_MakePoint(?,?),4326)::geography point)
            SELECT candidate.helper_id,
                EXISTS(
                    SELECT 1 FROM helper_categories hc
                    JOIN helper_profiles hp ON hp.user_id=hc.helper_id
                    JOIN users u ON u.id=hp.user_id
                    JOIN categories c ON c.id=hc.category_id AND c.active
                    JOIN tasks t ON t.category_id=c.id AND t.active
                    WHERE hc.helper_id=candidate.helper_id AND c.id=? AND t.id=?
                        AND u.role='HELPER' AND u.status='ACTIVE' AND hp.approval_status='APPROVED'
                ) AS task_eligible,
                ST_DWithin(ST_SetSRID(ST_MakePoint(candidate.longitude,candidate.latitude),4326)::geography,
                    target.point,?) AS covered,
                ST_Distance(ST_SetSRID(ST_MakePoint(candidate.longitude,candidate.latitude),4326)::geography,
                    target.point) AS distance_meters,
                (EXISTS(
                    SELECT 1 FROM bookings b WHERE b.helper_id=candidate.helper_id
                        AND b.status IN ('ASSIGNED','EN_ROUTE','STARTED')
                        AND (b.status='STARTED' OR COALESCE(b.scheduled_at,b.assigned_at,b.created_at)<=?::timestamptz)
                ) OR EXISTS(
                    SELECT 1 FROM helper_booking_reservations reservation WHERE reservation.helper_id=candidate.helper_id
                        AND reservation.released_at IS NULL AND reservation.occupied_start<?::timestamptz
                        AND reservation.occupied_end>?::timestamptz
                )) AS busy
            FROM candidates candidate CROSS JOIN target
            ORDER BY candidate.helper_id
            """.formatted(values), (rs, rowNum) -> new CandidateDecision(rs.getLong("helper_id"),
                rs.getBoolean("task_eligible"), rs.getBoolean("covered"), rs.getBoolean("busy"),
                rs.getDouble("distance_meters")), args.toArray());
    }

    private void requirePolicy() {
        if (!workflow.enabled() || !workflow.policyApproved()) {
            throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "DIRECT_DISPATCH_UNAVAILABLE",
                    "Approved instant dispatch is not active");
        }
    }

    private static ApiException bad(String code, String message) {
        return new ApiException(HttpStatus.BAD_REQUEST, code, message);
    }
}
