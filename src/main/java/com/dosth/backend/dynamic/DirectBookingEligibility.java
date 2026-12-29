package com.dosth.backend.dynamic;

import com.dosth.backend.common.exception.ApiException;
import com.dosth.backend.config.HelperMobileProperties;
import com.dosth.backend.config.HelperWorkflowProperties;
import com.dosth.backend.config.ScheduledFulfilmentProperties;
import com.dosth.backend.dto.HelperWorkflowDtos.Booking;
import com.dosth.backend.service.HelperEligibilityService;
import com.dosth.backend.service.HelperLocationFreshness;
import com.dosth.backend.service.HelperMobilePresenceStore;
import com.dosth.backend.service.HelperSchedulingService;
import com.dosth.backend.service.ScheduledAvailabilityProtection;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import static com.dosth.backend.repository.HelperBookingRepository.at;

/** Shared server-side checks for quotation, discovery and reconfirming an instant or scheduled direct assignment. */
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
    private final HelperSchedulingService scheduling;
    private final ScheduledFulfilmentProperties scheduledPolicy;

    @Autowired(required = false)
    private ScheduledAvailabilityProtection scheduledProtection;

    public DirectBookingEligibility(JdbcTemplate jdbc, HelperEligibilityService helpers,
            HelperMobilePresenceStore presence, HelperMobileProperties mobile,
            HelperWorkflowProperties workflow) {
        this(jdbc, helpers, presence, mobile, workflow, null, ScheduledFulfilmentProperties.defaults());
    }

    @Autowired
    public DirectBookingEligibility(JdbcTemplate jdbc, HelperEligibilityService helpers,
            HelperMobilePresenceStore presence, HelperMobileProperties mobile,
            HelperWorkflowProperties workflow,
            @Autowired(required = false) HelperSchedulingService scheduling,
            @Autowired(required = false) ScheduledFulfilmentProperties scheduledPolicy) {
        this.jdbc = jdbc;
        this.helpers = helpers;
        this.presence = presence;
        this.mobile = mobile;
        this.workflow = workflow;
        this.scheduling = scheduling;
        this.scheduledPolicy = scheduledPolicy != null ? scheduledPolicy : ScheduledFulfilmentProperties.defaults();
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

        if (!isTaskEligible(helperId, categoryId, taskId, configurationId, "INSTANT", now)) {
            throw new ApiException(HttpStatus.CONFLICT, "DIRECT_TASK_NOT_ELIGIBLE",
                    configurationId != null
                            ? "The selected helper is not authorized for this currently published task"
                            : "The selected helper is not authorized for this task under fallback direct booking");
        }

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

    /**
     * Validates direct scheduled eligibility for a specific helper without requiring live online presence or GPS.
     * Reuses HelperEligibilityService, helper_service_areas at scheduledAt, and the shared scheduling availability check.
     */
    public void requireScheduledEligible(long helperId, long categoryId, long taskId, Long configurationId,
            BigDecimal latitude, BigDecimal longitude, BigDecimal durationHours, Instant scheduledAt, Instant now) {
        if (helperId <= 0) throw bad("INVALID_SELECTED_HELPER", "A positive selectedHelperId is required");
        requireDirectScheduledBookingEnabled();
        var helper = helpers.check(helperId);
        if (!helper.eligible()) {
            throw new ApiException(HttpStatus.CONFLICT, "DIRECT_HELPER_INELIGIBLE",
                    "The selected helper does not meet current account and KYC requirements");
        }

        if (!isTaskEligible(helperId, categoryId, taskId, configurationId, "SCHEDULED", now)) {
            throw new ApiException(HttpStatus.CONFLICT, "DIRECT_TASK_NOT_ELIGIBLE",
                    configurationId != null
                            ? "The selected helper is not authorized for this currently published scheduled task"
                            : "The selected helper is not authorized for this task under scheduled fallback direct booking");
        }

        if (scheduledAt == null || !scheduledAt.isAfter(now)) {
            throw new ApiException(HttpStatus.CONFLICT, "SCHEDULED_TIME_TOO_SOON",
                    "Scheduled service must be in the future");
        }
        if (durationHours == null || durationHours.signum() <= 0) {
            throw new ApiException(HttpStatus.CONFLICT, "DIRECT_DURATION_UNAVAILABLE",
                    "The service has no valid execution duration for availability checks");
        }

        if (!coversFutureLocation(helperId, categoryId, latitude, longitude, scheduledAt)) {
            throw new ApiException(HttpStatus.CONFLICT, "HELPER_OUT_OF_COVERAGE",
                    "The selected helper does not cover the service address at the scheduled time");
        }

        Booking synthetic = new Booking(0L, 0L, null, categoryId, "", "SCHEDULED", "SEARCHING", "",
                latitude.doubleValue(), longitude.doubleValue(), scheduledAt, durationHours,
                BigDecimal.ZERO, null, null, 0, null);
        if (!isAvailableForScheduledInterval(helperId, synthetic, now)) {
            throw new ApiException(HttpStatus.CONFLICT, "HELPER_UNAVAILABLE",
                    "The selected helper is unavailable or has a conflicting schedule at the requested time");
        }
    }

    /**
     * Single seam delegating to the shared SSFE HelperSchedulingService availability check (including any pre-service
     * protection buffer merged into HelperSchedulingService without duplicating interval math here).
     */
    public boolean isAvailableForScheduledInterval(long helperId, Booking booking, Instant now) {
        if (scheduling == null) {
            throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "SCHEDULED_FULFILMENT_NOT_ENABLED",
                    "Scheduled fulfilment is not active");
        }
        return scheduling.available(helperId, booking, now);
    }

    public boolean coversFutureLocation(long helperId, long categoryId,
            BigDecimal latitude, BigDecimal longitude, Instant scheduledAt) {
        return Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT EXISTS(
                    SELECT 1 FROM helper_categories hc
                    JOIN categories c ON c.id=hc.category_id AND c.active
                    JOIN helper_service_areas a ON a.helper_id=hc.helper_id AND a.active
                    WHERE hc.helper_id=? AND hc.category_id=?
                      AND a.valid_from<=? AND (a.valid_until IS NULL OR a.valid_until>=?)
                      AND ST_DWithin(a.center,ST_SetSRID(ST_MakePoint(?,?),4326)::geography,a.radius_meters)
                )
                """, Boolean.class, helperId, categoryId, at(scheduledAt), at(scheduledAt),
                longitude.doubleValue(), latitude.doubleValue()));
    }

    private boolean isTaskEligible(long helperId, long categoryId, long taskId, Long configurationId,
            String bookingMode, Instant now) {
        String modeColumn = "SCHEDULED".equals(bookingMode) ? "r.supports_scheduled" : "r.supports_instant";
        if (configurationId != null) {
            return Boolean.TRUE.equals(jdbc.queryForObject("""
                    SELECT EXISTS(
                        SELECT 1 FROM helper_categories hc
                        JOIN helper_profiles hp ON hp.user_id=hc.helper_id
                        JOIN users u ON u.id=hp.user_id
                        JOIN categories c ON c.id=hc.category_id AND c.active
                        JOIN tasks t ON t.category_id=c.id AND t.active
                        JOIN service_configurations sc ON sc.task_id=t.id AND sc.active
                        JOIN service_configuration_revisions r ON r.id=sc.published_revision_id
                            AND r.configuration_id=sc.id AND r.state='PUBLISHED' AND %s
                            AND (r.effective_from IS NULL OR r.effective_from<=?::timestamptz)
                            AND (r.effective_until IS NULL OR r.effective_until>?::timestamptz)
                        WHERE hc.helper_id=? AND c.id=? AND t.id=? AND sc.id=?
                          AND u.role='HELPER' AND u.status='ACTIVE' AND hp.approval_status='APPROVED'
                    )
                    """.formatted(modeColumn), Boolean.class, now.toString(), now.toString(),
                    helperId, categoryId, taskId, configurationId));
        }
        return Boolean.TRUE.equals(jdbc.queryForObject("""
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

    public void lockHelperBeforeCategoryLocks(long helperId) {
        if (helperId > 0) helpers.check(helperId);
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

    /** Fails closed when direct scheduled dispatch or SSFE has not been explicitly enabled and approved. */
    public void requireDirectScheduledBookingEnabled() {
        requirePolicy();
        if (!scheduledPolicy.enabled() || !scheduledPolicy.policyApproved() || scheduling == null) {
            throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "SCHEDULED_FULFILMENT_NOT_ENABLED",
                    "Scheduled fulfilment is not active");
        }
    }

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
