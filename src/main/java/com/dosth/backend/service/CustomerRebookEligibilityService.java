package com.dosth.backend.service;

import com.dosth.backend.common.exception.ApiException;
import com.dosth.backend.config.HelperMobileProperties;
import com.dosth.backend.dto.ApiFieldError;
import com.dosth.backend.dto.CustomerPreviousHelperDtos.EligibleCategory;
import com.dosth.backend.dto.CustomerPreviousHelperDtos.LastCompletedService;
import com.dosth.backend.dto.CustomerPreviousHelperDtos.OfferedCategory;
import com.dosth.backend.dto.CustomerPreviousHelperDtos.OfferedTask;
import com.dosth.backend.dto.CustomerPreviousHelperDtos.RebookEligibilityResponse;
import com.dosth.backend.dto.CustomerPreviousHelperDtos.RebookHelperSummary;
import com.dosth.backend.dto.ProfilePictureUrls;
import com.dosth.backend.dynamic.DirectBookingEligibility;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.core.env.Environment;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Evaluates live direct-rebooking eligibility for a single previously booked helper against a
 * customer's chosen service coordinates without acquiring row locks.
 */
@Service
public class CustomerRebookEligibilityService {
    private static final String LAST_COMPLETED_WITH_HELPER_SQL = """
            SELECT b.helper_id, hp.full_name, hp.photo_object_key, hp.photo_media_type,
                   hp.photo_size_bytes, hp.photo_sha256, hp.approval_status,
                   u.status::text AS account_status, hp.rating_average, hp.rating_count,
                   b.category_id, c.name AS category_name,
                   array_remove(array_agg(t.id ORDER BY t.id), NULL) AS task_ids,
                   array_remove(array_agg(t.name ORDER BY t.id), NULL) AS task_names
            FROM bookings b
            JOIN job_sessions js ON js.booking_id = b.id AND js.ended_at IS NOT NULL
            JOIN categories c ON c.id = b.category_id
            JOIN helper_profiles hp ON hp.user_id = b.helper_id
            JOIN users u ON u.id = hp.user_id
            LEFT JOIN booking_items bi ON bi.booking_id = b.id
            LEFT JOIN tasks t ON t.id = bi.task_id AND t.category_id = b.category_id
            WHERE b.customer_id = ?
              AND b.helper_id = ?
              AND b.status::text IN ('COMPLETED', 'PAID')
            GROUP BY b.id, b.helper_id, hp.full_name, hp.photo_object_key, hp.photo_media_type,
                     hp.photo_size_bytes, hp.photo_sha256, hp.approval_status, u.status,
                     hp.rating_average, hp.rating_count, b.category_id, c.name, js.ended_at
            ORDER BY js.ended_at DESC, b.id DESC
            LIMIT 1
            """;

    private record HistoryRow(RebookHelperSummary helper, LastCompletedService lastCompletedService) {}

    private final JdbcTemplate jdbc;
    private final HelperMobilePresenceStore presence;
    private final HelperEligibilityService eligibility;
    private final DirectBookingEligibility directEligibility;
    private final HelperDirectOfferCatalog offerCatalog;
    private final HelperMobileProperties mobile;
    private final Environment environment;
    private final Clock clock;

    public CustomerRebookEligibilityService(
            JdbcTemplate jdbc,
            HelperMobilePresenceStore presence,
            HelperEligibilityService eligibility,
            DirectBookingEligibility directEligibility,
            HelperDirectOfferCatalog offerCatalog,
            HelperMobileProperties mobile,
            Environment environment,
            @Qualifier("helperMobileClock") Clock clock) {
        this.jdbc = jdbc;
        this.presence = presence;
        this.eligibility = eligibility;
        this.directEligibility = directEligibility;
        this.offerCatalog = offerCatalog;
        this.mobile = mobile;
        this.environment = environment;
        this.clock = clock;
    }

    @Transactional(readOnly = true)
    public RebookEligibilityResponse check(long customerId, long helperId,
            BigDecimal latitude, BigDecimal longitude) {
        validateInputs(helperId, latitude, longitude);
        requireDirectPolicies();

        if (!Boolean.TRUE.equals(jdbc.queryForObject(
                "SELECT EXISTS(SELECT 1 FROM users WHERE id = ? AND role = 'CUSTOMER' AND status = 'ACTIVE')",
                Boolean.class, customerId))) {
            throw new ApiException(HttpStatus.FORBIDDEN, "ACTIVE_CUSTOMER_REQUIRED",
                    "An active customer account is required");
        }

        List<HistoryRow> history = jdbc.query(LAST_COMPLETED_WITH_HELPER_SQL, (rs, n) -> {
            long id = rs.getLong("helper_id");
            long photoSize = rs.getLong("photo_size_bytes");
            boolean hasPhotoSize = !rs.wasNull();
            var picture = ProfilePictureUrls.publicHelperPictureIfVisible(
                    id, photoSize, hasPhotoSize,
                    rs.getString("photo_object_key"), rs.getString("photo_media_type"),
                    rs.getString("photo_sha256"), rs.getString("account_status"),
                    rs.getString("approval_status"));
            var summary = new RebookHelperSummary(
                    id, rs.getString("full_name"), picture.url(), picture.version(),
                    rs.getBigDecimal("rating_average"), rs.getInt("rating_count"));
            var lastService = new LastCompletedService(
                    rs.getLong("category_id"), rs.getString("category_name"),
                    CustomerPreviousHelpersService.readLongArray(rs.getArray("task_ids")),
                    CustomerPreviousHelpersService.readStringArray(rs.getArray("task_names")));
            return new HistoryRow(summary, lastService);
        }, customerId, helperId);

        if (history.isEmpty()) {
            throw new ApiException(HttpStatus.NOT_FOUND, "REBOOK_HELPER_NOT_FOUND",
                    "No completed booking history found for this helper");
        }
        HistoryRow row = history.getFirst();

        Instant now = clock.instant();
        HelperEligibilityService.Eligibility helperEligibility = eligibility.check(helperId);
        HelperMobilePresenceStore.Presence state = presence.read(helperId, now);
        boolean fresh = state.online() && HelperLocationFreshness.isFresh(state.location(), now, mobile);
        boolean covered = false;
        if (state.online() && fresh && state.location() != null) {
            covered = directEligibility.isWithinCoverage(
                    state.location().latitude(), state.location().longitude(), latitude, longitude);
        }
        boolean busy = directEligibility.hasBusyConflict(helperId, now, now.plusSeconds(1));
        List<EligibleCategory> categories = offerCatalog.eligibleCategories(helperId, now);

        LinkedHashSet<String> reasons = new LinkedHashSet<>(helperEligibility.reasons());
        if (!state.online()) {
            reasons.add("OFFLINE");
        } else if (!fresh) {
            reasons.add("LOCATION_STALE");
        }
        if (state.online() && fresh && !covered) {
            reasons.add("OUT_OF_COVERAGE");
        }
        if (busy) {
            reasons.add("BUSY");
        }
        if (categories.isEmpty()) {
            reasons.add("NO_ELIGIBLE_TASKS");
        }

        boolean eligible = helperEligibility.eligible()
                && state.online()
                && fresh
                && covered
                && !busy
                && !categories.isEmpty();

        List<OfferedCategory> offeredCategories = categories.stream()
                .map(c -> new OfferedCategory(
                        c.categoryId(),
                        c.categoryName(),
                        c.tasks().stream().map(t -> new OfferedTask(t.taskId(), t.taskName())).toList()))
                .toList();

        return new RebookEligibilityResponse(
                row.helper(),
                eligible,
                List.copyOf(reasons),
                offeredCategories,
                row.lastCompletedService());
    }

    private void requireDirectPolicies() {
        if (!environment.getProperty("dynamic.booking.quote-policy-approved", Boolean.class, false)) {
            throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "QUOTE_POLICY_UNAPPROVED",
                    "Direct booking quotes are not currently approved");
        }
        if (!environment.getProperty("dynamic.booking.confirmation-policy-approved", Boolean.class, false)) {
            throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "CONFIRMATION_POLICY_UNAPPROVED",
                    "Direct booking confirmations are not currently approved");
        }
        if (directEligibility == null) {
            throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "DIRECT_DISPATCH_UNAVAILABLE",
                    "Approved instant dispatch is not active");
        }
        directEligibility.requireDirectBookingEnabled();
    }

    private static void validateInputs(long helperId, BigDecimal latitude, BigDecimal longitude) {
        List<ApiFieldError> fieldErrors = new ArrayList<>();
        if (helperId <= 0) {
            fieldErrors.add(new ApiFieldError("helperId", "Helper ID must be positive"));
        }
        if (!isValidCoordinate(latitude, 90)) {
            fieldErrors.add(new ApiFieldError("latitude", "Latitude must be between -90 and 90"));
        }
        if (!isValidCoordinate(longitude, 180)) {
            fieldErrors.add(new ApiFieldError("longitude", "Longitude must be between -180 and 180"));
        }
        if (!fieldErrors.isEmpty()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR",
                    "Request validation failed", fieldErrors);
        }
    }

    private static boolean isValidCoordinate(BigDecimal value, int maxAbs) {
        return value != null
                && value.abs().compareTo(BigDecimal.valueOf(maxAbs)) <= 0
                && value.precision() <= 32
                && Math.abs((long) value.scale()) <= 32;
    }
}
