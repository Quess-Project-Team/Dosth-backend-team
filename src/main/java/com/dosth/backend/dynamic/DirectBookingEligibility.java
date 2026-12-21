package com.dosth.backend.dynamic;

import com.dosth.backend.common.exception.ApiException;
import com.dosth.backend.config.HelperMobileProperties;
import com.dosth.backend.config.HelperWorkflowProperties;
import com.dosth.backend.service.HelperEligibilityService;
import com.dosth.backend.service.HelperMobilePresenceStore;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/** Shared server-side checks for quoting and reconfirming an instant direct assignment. */
@Service
public class DirectBookingEligibility {
    private final JdbcTemplate jdbc;
    private final HelperEligibilityService helpers;
    private final HelperMobilePresenceStore presence;
    private final HelperMobileProperties mobile;
    private final HelperWorkflowProperties workflow;

    public DirectBookingEligibility(JdbcTemplate jdbc, HelperEligibilityService helpers,
            HelperMobilePresenceStore presence, HelperMobileProperties mobile,
            HelperWorkflowProperties workflow) {
        this.jdbc = jdbc; this.helpers = helpers; this.presence = presence;
        this.mobile = mobile; this.workflow = workflow;
    }

    public void requireEligible(long helperId, long categoryId, long taskId, long configurationId,
            BigDecimal latitude, BigDecimal longitude, BigDecimal durationHours, Instant now) {
        if (helperId <= 0) throw bad("INVALID_SELECTED_HELPER", "A positive selectedHelperId is required");
        if (!workflow.enabled() || !workflow.policyApproved()) {
            throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "DIRECT_DISPATCH_UNAVAILABLE",
                    "Approved instant dispatch is not active");
        }
        var helper = helpers.check(helperId);
        if (!helper.eligible()) throw new ApiException(HttpStatus.CONFLICT, "DIRECT_HELPER_INELIGIBLE",
                "The selected helper does not meet current account and KYC requirements");
        boolean taskEligible = Boolean.TRUE.equals(jdbc.queryForObject("""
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
        if (!taskEligible) throw new ApiException(HttpStatus.CONFLICT, "DIRECT_TASK_NOT_ELIGIBLE",
                "The selected helper is not authorized for this currently published task");

        var current = presence.read(helperId, now);
        var location = current.location();
        if (!current.online()) throw new ApiException(HttpStatus.CONFLICT, "HELPER_OFFLINE",
                "The selected helper is offline");
        if (location == null || location.capturedAt().isAfter(now)
                || !location.freshUntil().isAfter(now)
                || location.capturedAt().plus(mobile.locationMaxAge()).isBefore(now)) {
            throw new ApiException(HttpStatus.CONFLICT, "HELPER_LOCATION_STALE",
                    "The selected helper needs a fresh GPS location");
        }
        boolean covered = Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT ST_DWithin(
                    ST_SetSRID(ST_MakePoint(?,?),4326)::geography,
                    ST_SetSRID(ST_MakePoint(?,?),4326)::geography, ?)
                """, Boolean.class, location.longitude(), location.latitude(),
                longitude.doubleValue(), latitude.doubleValue(), workflow.radiusMeters()));
        if (!covered) throw new ApiException(HttpStatus.CONFLICT, "HELPER_OUT_OF_COVERAGE",
                "The selected helper is outside the configured service coverage");

        long durationSeconds = durationHours.multiply(BigDecimal.valueOf(3600))
                .setScale(0, RoundingMode.CEILING).longValueExact();
        Instant end = now.plusSeconds(durationSeconds).plus(workflow.travelBuffer());
        boolean busy = Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT EXISTS(
                    SELECT 1 FROM bookings b WHERE b.helper_id=?
                      AND b.status IN ('ASSIGNED','EN_ROUTE','STARTED')
                      AND (b.status='STARTED' OR COALESCE(b.scheduled_at,b.assigned_at,b.created_at)<=?)
                ) OR EXISTS(
                    SELECT 1 FROM helper_booking_reservations r WHERE r.helper_id=?
                      AND r.released_at IS NULL AND r.occupied_start<? AND r.occupied_end>?
                )
                """, Boolean.class, helperId, now.toString(), helperId, end.toString(), now.toString()));
        if (busy) throw new ApiException(HttpStatus.CONFLICT, "HELPER_UNAVAILABLE",
                "The selected helper has a conflicting booking or reservation");
    }

    private static ApiException bad(String code, String message) {
        return new ApiException(HttpStatus.BAD_REQUEST, code, message);
    }
}
