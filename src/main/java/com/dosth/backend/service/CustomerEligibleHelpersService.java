package com.dosth.backend.service;

import com.dosth.backend.common.exception.ApiException;
import com.dosth.backend.config.HelperMobileProperties;
import com.dosth.backend.config.ScheduledFulfilmentProperties;
import com.dosth.backend.dto.CustomerEligibleHelperDtos.EligibleHelper;
import com.dosth.backend.dto.CustomerMobileDtos.CustomerPageResponse;
import com.dosth.backend.dto.HelperWorkflowDtos.Booking;
import com.dosth.backend.dto.ProfilePictureUrls;
import com.dosth.backend.dynamic.DirectBookingEligibility;
import com.dosth.backend.dynamic.DirectBookingFallbackPricing;
import com.dosth.backend.dynamic.ScheduledBookingTimePolicy;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.Set;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.core.env.Environment;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import static com.dosth.backend.repository.HelperBookingRepository.at;

/** Service-wise Helper discovery; direct quotes independently revalidate booking requirements. */
@Service
public class CustomerEligibleHelpersService {
    private static final int CANDIDATE_BATCH_SIZE = 250;
    private static final int MAX_RESULT_WINDOW = 10_000;
    private static final BigDecimal DEFAULT_SCHEDULED_DURATION_HOURS = BigDecimal.ONE;
    private static final BigDecimal MAX_DURATION_HOURS = new BigDecimal("24");
    private static final Comparator<Ranked> RANKING = Comparator.comparingDouble(Ranked::exactDistanceMeters)
            .thenComparingLong(value -> value.candidate().helperId());
    private static final Comparator<Ranked> SCHEDULED_RANKING = Comparator
            .comparingLong((Ranked r) -> roundTo100Meters(r.exactDistanceMeters()))
            .thenComparingLong(value -> value.candidate().helperId());

    private record Candidate(long helperId, String displayName, String photoObjectKey, String photoMediaType,
            long photoSizeBytes, String photoSha256, BigDecimal rating, int reviewCount, double areaDistanceMeters) {
        Candidate(long helperId, String displayName, String photoObjectKey, String photoMediaType,
                long photoSizeBytes, String photoSha256, BigDecimal rating, int reviewCount) {
            this(helperId, displayName, photoObjectKey, photoMediaType, photoSizeBytes, photoSha256, rating, reviewCount, 0.0);
        }
    }
    private record Ranked(Candidate candidate, double exactDistanceMeters) {}

    private final JdbcTemplate jdbc;
    private final HelperEligibilityService helperEligibility;
    private final HelperMobilePresenceStore presence;
    private final DirectBookingEligibility directEligibility;
    private final DirectBookingFallbackPricing fallbackPricing;
    private final HelperMobileProperties mobile;
    private final Environment environment;
    private final Clock clock;
    private final HelperSchedulingService helperScheduling;
    private final ScheduledFulfilmentProperties scheduledPolicy;
    private final ScheduledBookingTimePolicy scheduledTimePolicy;

    public CustomerEligibleHelpersService(JdbcTemplate jdbc, HelperEligibilityService helperEligibility,
            HelperMobilePresenceStore presence, DirectBookingEligibility directEligibility,
            HelperMobileProperties mobile, Environment environment,
            @Qualifier("helperMobileClock") Clock clock) {
        this(jdbc, helperEligibility, presence, directEligibility, null, mobile, environment, clock);
    }

    public CustomerEligibleHelpersService(JdbcTemplate jdbc, HelperEligibilityService helperEligibility,
            HelperMobilePresenceStore presence, DirectBookingEligibility directEligibility,
            DirectBookingFallbackPricing fallbackPricing, HelperMobileProperties mobile, Environment environment,
            @Qualifier("helperMobileClock") Clock clock) {
        this(jdbc, helperEligibility, presence, directEligibility, fallbackPricing, mobile, environment, clock,
                null, ScheduledFulfilmentProperties.defaults());
    }

    @Autowired
    public CustomerEligibleHelpersService(JdbcTemplate jdbc, HelperEligibilityService helperEligibility,
            HelperMobilePresenceStore presence, DirectBookingEligibility directEligibility,
            DirectBookingFallbackPricing fallbackPricing, HelperMobileProperties mobile, Environment environment,
            @Qualifier("helperMobileClock") Clock clock,
            @Autowired(required = false) HelperSchedulingService helperScheduling,
            @Autowired(required = false) ScheduledFulfilmentProperties scheduledPolicy) {
        this.jdbc = jdbc;
        this.helperEligibility = helperEligibility;
        this.presence = presence;
        this.directEligibility = directEligibility;
        this.fallbackPricing = fallbackPricing;
        this.mobile = mobile;
        this.environment = environment;
        this.clock = clock;
        this.helperScheduling = helperScheduling;
        this.scheduledPolicy = scheduledPolicy != null ? scheduledPolicy : ScheduledFulfilmentProperties.defaults();
        this.scheduledTimePolicy = new ScheduledBookingTimePolicy(this.scheduledPolicy);
    }

    @Transactional(readOnly = true, isolation = org.springframework.transaction.annotation.Isolation.REPEATABLE_READ)
    public CustomerPageResponse<EligibleHelper> list(long customerId, long categoryId, long taskId,
            BigDecimal latitude, BigDecimal longitude, int page, int size) {
        return list(customerId, categoryId, taskId, latitude, longitude, page, size, "INSTANT", null, null);
    }

    @Transactional(readOnly = true, isolation = org.springframework.transaction.annotation.Isolation.REPEATABLE_READ)
    public CustomerPageResponse<EligibleHelper> list(long customerId, long categoryId, long taskId,
            BigDecimal latitude, BigDecimal longitude, int page, int size,
            String bookingMode, Instant scheduledAt, BigDecimal durationHours) {
        validateRequest(categoryId, taskId, latitude, longitude, page, size);
        String normalizedMode = normalizeBookingMode(bookingMode);
        boolean scheduled = "SCHEDULED".equals(normalizedMode);
        if (!scheduled && scheduledAt != null) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_SCHEDULE",
                    "Instant discovery must not include scheduledAt");
        }
        if (durationHours != null && (durationHours.signum() <= 0 || durationHours.compareTo(MAX_DURATION_HOURS) > 0)) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_DURATION",
                    "durationHours must be positive and at most 24 hours");
        }

        long offset = (long) page * size;
        if (offset >= MAX_RESULT_WINDOW) throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_PAGE",
                "Requested page is outside the supported result window");
        if (!environment.getProperty("dynamic.booking.quote-policy-approved", Boolean.class, false)) {
            throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "QUOTE_POLICY_UNAPPROVED",
                    "Direct booking quotes are not currently approved");
        }
        if (!environment.getProperty("dynamic.booking.confirmation-policy-approved", Boolean.class, false)) {
            throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "CONFIRMATION_POLICY_UNAPPROVED",
                    "Direct booking confirmations are not currently approved");
        }
        directEligibility.requireDirectBookingEnabled();

        Instant now = clock.instant();
        if (scheduled) {
            if (!environment.getProperty("dynamic.booking.scheduling-policy-approved", Boolean.class, false)) {
                throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "QUOTE_POLICY_UNAPPROVED",
                        "Quote policy is not approved or configured");
            }
            if (!scheduledPolicy.enabled() || !scheduledPolicy.policyApproved() || helperScheduling == null) {
                throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "SCHEDULED_FULFILMENT_NOT_ENABLED",
                        "Scheduled fulfilment is not active");
            }
            scheduledTimePolicy.validate(scheduledAt, now);
        }

        if (!Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT EXISTS(SELECT 1 FROM users WHERE id=? AND role='CUSTOMER' AND status='ACTIVE')
                """, Boolean.class, customerId))) {
            throw new ApiException(HttpStatus.FORBIDDEN, "ACTIVE_CUSTOMER_REQUIRED", "An active customer account is required");
        }
        if (!Boolean.TRUE.equals(jdbc.queryForObject(
                "SELECT EXISTS(SELECT 1 FROM categories WHERE id=? AND active)", Boolean.class, categoryId))) {
            throw new ApiException(HttpStatus.NOT_FOUND, "CATEGORY_NOT_FOUND", "Category not found or inactive");
        }
        if (!Boolean.TRUE.equals(jdbc.queryForObject(
                "SELECT EXISTS(SELECT 1 FROM tasks WHERE id=? AND category_id=? AND active)",
                Boolean.class, taskId, categoryId))) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_TASK_SELECTION",
                    "Select an active task belonging to the requested category");
        }

        if (scheduled) {
            return listScheduled(categoryId, taskId, latitude, longitude, page, size, offset,
                    scheduledAt, durationHours, now);
        }

        boolean directBookingConfigured = fallbackPricing != null
                ? fallbackPricing.isDirectBookingAvailable(categoryId, taskId, now)
                : Boolean.TRUE.equals(jdbc.queryForObject("""
                        SELECT EXISTS(
                        SELECT 1
                        FROM service_configurations sc
                        JOIN service_configuration_revisions r ON r.id=sc.published_revision_id
                            AND r.configuration_id=sc.id AND r.state='PUBLISHED' AND r.supports_instant
                            AND (r.effective_from IS NULL OR r.effective_from<=?::timestamptz)
                            AND (r.effective_until IS NULL OR r.effective_until>?::timestamptz)
                        JOIN tasks t ON t.id=sc.task_id AND t.id=? AND t.category_id=? AND t.active
                        JOIN categories c ON c.id=t.category_id AND c.active
                        WHERE sc.active
                        )
                        """, Boolean.class, now.toString(), now.toString(), taskId, categoryId));

        int resultWindow = (int) Math.min(offset + size, MAX_RESULT_WINDOW);
        PriorityQueue<Ranked> best = new PriorityQueue<>(resultWindow, RANKING.reversed());
        long[] total = {0};
        long lastHelperId = 0;
        while (true) {
            List<Candidate> batch = candidates(categoryId, taskId, lastHelperId);
            if (batch.isEmpty()) break;
            lastHelperId = batch.getLast().helperId();
            addEligible(batch, categoryId, taskId, latitude, longitude, now,
                    best, total, resultWindow);
            if (batch.size() < CANDIDATE_BATCH_SIZE) break;
        }

        List<Ranked> retained = best.stream().sorted(RANKING).toList();
        long accessible = Math.min(total[0], MAX_RESULT_WINDOW);
        int from = (int) Math.min(accessible, offset);
        int to = (int) Math.min(accessible, offset + size);
        List<EligibleHelper> content = retained.subList(from, to).stream()
                .map(ranked -> response(ranked, true, directBookingConfigured)).toList();
        int totalPages = (int) ((accessible + size - 1) / size);
        return new CustomerPageResponse<>(content, page, size, total[0], totalPages,
                page == 0, page >= totalPages - 1);
    }

    private CustomerPageResponse<EligibleHelper> listScheduled(long categoryId, long taskId,
            BigDecimal latitude, BigDecimal longitude, int page, int size, long offset,
            Instant scheduledAt, BigDecimal durationHours, Instant now) {
        boolean directBookingConfigured = isScheduledDirectConfigured(categoryId, taskId, now);
        BigDecimal effectiveDuration = resolveScheduledDuration(categoryId, taskId, durationHours, now);

        int resultWindow = (int) Math.min(offset + size, MAX_RESULT_WINDOW);
        PriorityQueue<Ranked> best = new PriorityQueue<>(resultWindow, SCHEDULED_RANKING.reversed());
        long[] total = {0};
        long lastHelperId = 0;
        Booking syntheticBooking = new Booking(0L, 0L, null, categoryId, "", "SCHEDULED", "SEARCHING", "",
                latitude.doubleValue(), longitude.doubleValue(), scheduledAt, effectiveDuration,
                BigDecimal.ZERO, null, null, 0, null);
        while (true) {
            List<Candidate> batch = scheduledCandidates(categoryId, taskId, latitude, longitude, scheduledAt, lastHelperId);
            if (batch.isEmpty()) break;
            lastHelperId = batch.getLast().helperId();
            addScheduledEligible(batch, syntheticBooking, now, best, total, resultWindow);
            if (batch.size() < CANDIDATE_BATCH_SIZE) break;
        }

        List<Ranked> retained = best.stream().sorted(SCHEDULED_RANKING).toList();
        long accessible = Math.min(total[0], MAX_RESULT_WINDOW);
        int from = (int) Math.min(accessible, offset);
        int to = (int) Math.min(accessible, offset + size);
        List<Ranked> slice = retained.subList(from, to);
        Map<Long, Boolean> liveAvailable = readNonBlockingLiveAvailability(slice, now);
        List<EligibleHelper> content = slice.stream()
                .map(ranked -> response(ranked, liveAvailable.getOrDefault(ranked.candidate().helperId(), false),
                        directBookingConfigured))
                .toList();
        int totalPages = (int) ((accessible + size - 1) / size);
        return new CustomerPageResponse<>(content, page, size, total[0], totalPages,
                page == 0, page >= totalPages - 1);
    }

    private boolean isScheduledDirectConfigured(long categoryId, long taskId, Instant now) {
        if (fallbackPricing != null) {
            var published = fallbackPricing.publishedState(categoryId, taskId, now);
            if (published.present()) {
                return published.supportsScheduled();
            }
            return fallbackPricing.supportsScheduledFallback(categoryId, taskId, now);
        }
        return Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT EXISTS(
                SELECT 1
                FROM service_configurations sc
                JOIN service_configuration_revisions r ON r.id=sc.published_revision_id
                    AND r.configuration_id=sc.id AND r.state='PUBLISHED' AND r.supports_scheduled
                    AND (r.effective_from IS NULL OR r.effective_from<=?::timestamptz)
                    AND (r.effective_until IS NULL OR r.effective_until>?::timestamptz)
                JOIN tasks t ON t.id=sc.task_id AND t.id=? AND t.category_id=? AND t.active
                JOIN categories c ON c.id=t.category_id AND c.active
                WHERE sc.active
                )
                """, Boolean.class, now.toString(), now.toString(), taskId, categoryId));
    }

    private BigDecimal resolveScheduledDuration(long categoryId, long taskId, BigDecimal requestedDuration, Instant now) {
        if (requestedDuration != null) {
            return requestedDuration;
        }
        if (fallbackPricing != null) {
            var rate = fallbackPricing.findActiveRate(categoryId, taskId, now);
            if (rate.isPresent() && rate.get().minimumHours() != null && rate.get().minimumHours().signum() > 0) {
                return rate.get().minimumHours();
            }
        }
        return DEFAULT_SCHEDULED_DURATION_HOURS;
    }

    private List<Candidate> candidates(long categoryId, long taskId, long lastHelperId) {
        return jdbc.query("""
                SELECT hp.user_id AS helper_id,hp.full_name,hp.photo_object_key,hp.photo_media_type,
                       hp.photo_size_bytes,hp.photo_sha256,hp.rating_average,hp.rating_count
                FROM helper_categories hc
                JOIN categories c ON c.id=hc.category_id AND c.id=? AND c.active
                JOIN tasks t ON t.id=? AND t.category_id=c.id AND t.active
                JOIN helper_profiles hp ON hp.user_id=hc.helper_id AND hp.approval_status='APPROVED'
                JOIN users u ON u.id=hp.user_id AND u.role='HELPER' AND u.status='ACTIVE'
                WHERE hp.user_id>? ORDER BY hp.user_id LIMIT ?
                """, (rs, row) -> {
                    long pictureSize = rs.getLong("photo_size_bytes");
                    if (rs.wasNull()) pictureSize = 0;
                    return new Candidate(rs.getLong("helper_id"), rs.getString("full_name"),
                            rs.getString("photo_object_key"), rs.getString("photo_media_type"), pictureSize,
                            rs.getString("photo_sha256"), rs.getBigDecimal("rating_average"),
                            rs.getInt("rating_count"));
                }, categoryId, taskId, lastHelperId,
                CANDIDATE_BATCH_SIZE);
    }

    private List<Candidate> scheduledCandidates(long categoryId, long taskId, BigDecimal latitude,
            BigDecimal longitude, Instant scheduledAt, long lastHelperId) {
        return jdbc.query("""
                SELECT hp.user_id AS helper_id,hp.full_name,hp.photo_object_key,hp.photo_media_type,
                       hp.photo_size_bytes,hp.photo_sha256,hp.rating_average,hp.rating_count,
                       MIN(ST_Distance(a.center, ST_SetSRID(ST_MakePoint(?,?),4326)::geography)) AS distance_meters
                FROM helper_categories hc
                JOIN categories c ON c.id=hc.category_id AND c.id=? AND c.active
                JOIN tasks t ON t.id=? AND t.category_id=c.id AND t.active
                JOIN helper_profiles hp ON hp.user_id=hc.helper_id AND hp.approval_status='APPROVED'
                JOIN users u ON u.id=hp.user_id AND u.role='HELPER' AND u.status='ACTIVE'
                JOIN helper_service_areas a ON a.helper_id=hp.user_id AND a.active
                    AND a.valid_from<=? AND (a.valid_until IS NULL OR a.valid_until>=?)
                    AND ST_DWithin(a.center, ST_SetSRID(ST_MakePoint(?,?),4326)::geography, a.radius_meters)
                WHERE hp.user_id>?
                GROUP BY hp.user_id,hp.full_name,hp.photo_object_key,hp.photo_media_type,
                         hp.photo_size_bytes,hp.photo_sha256,hp.rating_average,hp.rating_count
                ORDER BY hp.user_id LIMIT ?
                """, (rs, row) -> {
                    long pictureSize = rs.getLong("photo_size_bytes");
                    if (rs.wasNull()) pictureSize = 0;
                    return new Candidate(rs.getLong("helper_id"), rs.getString("full_name"),
                            rs.getString("photo_object_key"), rs.getString("photo_media_type"), pictureSize,
                            rs.getString("photo_sha256"), rs.getBigDecimal("rating_average"),
                            rs.getInt("rating_count"), rs.getDouble("distance_meters"));
                }, longitude.doubleValue(), latitude.doubleValue(), categoryId, taskId,
                at(scheduledAt), at(scheduledAt), longitude.doubleValue(), latitude.doubleValue(),
                lastHelperId, CANDIDATE_BATCH_SIZE);
    }

    private void addEligible(List<Candidate> candidates, long categoryId, long taskId,
            BigDecimal latitude, BigDecimal longitude, Instant now, PriorityQueue<Ranked> best,
            long[] total, int resultWindow) {
        Map<Long, HelperEligibilityService.Eligibility> kycs = helperEligibility.checkAll(
                candidates.stream().map(Candidate::helperId).toList());
        List<Candidate> approved = candidates.stream().filter(candidate ->
                kycs.getOrDefault(candidate.helperId(), new HelperEligibilityService.Eligibility(false, List.of())).eligible()).toList();
        if (approved.isEmpty()) return;

        Map<Long, HelperMobilePresenceStore.Presence> live = presence.readAll(
                approved.stream().map(Candidate::helperId).toList(), now);
        List<DirectBookingEligibility.LiveCandidate> located = new ArrayList<>();
        for (Candidate candidate : approved) {
            HelperMobilePresenceStore.Presence state = live.get(candidate.helperId());
            if (state == null || !state.online() || state.location() == null) continue;
            var location = state.location();
            if (!HelperLocationFreshness.isFresh(location, now, mobile)) continue;
            located.add(new DirectBookingEligibility.LiveCandidate(candidate.helperId(),
                    location.latitude(), location.longitude()));
        }
        if (located.isEmpty()) return;

        Map<Long, Candidate> byId = candidates.stream().collect(java.util.stream.Collectors.toMap(
                Candidate::helperId, candidate -> candidate));
        for (DirectBookingEligibility.CandidateDecision decision : directEligibility.evaluateDiscoveryCandidates(
                located, categoryId, taskId, latitude, longitude, now)) {
            if (decision.taskEligible() && decision.covered() && !decision.busy()) {
                Candidate candidate = byId.get(decision.helperId());
                if (candidate != null) {
                    Ranked ranked = new Ranked(candidate, decision.distanceMeters());
                    total[0]++;
                    if (best.size() < resultWindow) best.add(ranked);
                    else if (RANKING.compare(ranked, best.peek()) < 0) {
                        best.poll();
                        best.add(ranked);
                    }
                }
            }
        }
    }

    private void addScheduledEligible(List<Candidate> candidates, Booking syntheticBooking,
            Instant now, PriorityQueue<Ranked> best, long[] total, int resultWindow) {
        Map<Long, HelperEligibilityService.Eligibility> kycs = helperEligibility.checkAll(
                candidates.stream().map(Candidate::helperId).toList());
        List<Long> approvedIds = candidates.stream()
                .map(Candidate::helperId)
                .filter(id -> kycs.getOrDefault(id, new HelperEligibilityService.Eligibility(false, List.of())).eligible())
                .toList();
        if (approvedIds.isEmpty()) return;

        Set<Long> available = helperScheduling.available(approvedIds, syntheticBooking, now);
        if (available.isEmpty()) return;

        for (Candidate candidate : candidates) {
            if (!available.contains(candidate.helperId())) continue;
            Ranked ranked = new Ranked(candidate, candidate.areaDistanceMeters());
            total[0]++;
            if (best.size() < resultWindow) best.add(ranked);
            else if (SCHEDULED_RANKING.compare(ranked, best.peek()) < 0) {
                best.poll();
                best.add(ranked);
            }
        }
    }

    private Map<Long, Boolean> readNonBlockingLiveAvailability(List<Ranked> slice, Instant now) {
        if (presence == null || mobile == null || slice.isEmpty()) return Map.of();
        try {
            Map<Long, HelperMobilePresenceStore.Presence> states = presence.readAll(
                    slice.stream().map(r -> r.candidate().helperId()).toList(), now);
            Map<Long, Boolean> result = new java.util.HashMap<>();
            for (var entry : states.entrySet()) {
                var state = entry.getValue();
                result.put(entry.getKey(),
                        state != null && state.online() && HelperLocationFreshness.isFresh(state.location(), now, mobile));
            }
            return result;
        } catch (RuntimeException ignored) {
            return Map.of();
        }
    }

    private static long roundTo100Meters(double exactMeters) {
        return Math.max(0, Math.round(exactMeters / 100.0) * 100);
    }

    private static EligibleHelper response(Ranked ranked, boolean availableNow, boolean directBookingConfigured) {
        Candidate candidate = ranked.candidate();
        boolean completePicture = candidate.photoSizeBytes() > 0 && candidate.photoObjectKey() != null
                && candidate.photoMediaType() != null;
        String version = completePicture ? ProfilePictureUrls.versionToken(candidate.photoSha256()) : null;
        String url = version == null ? null : ProfilePictureUrls.publicHelperPicture(candidate.helperId(), candidate.photoSha256());
        long approximateDistance = roundTo100Meters(ranked.exactDistanceMeters());
        return new EligibleHelper(candidate.helperId(), candidate.displayName(), url, version,
                candidate.rating(), candidate.reviewCount(), approximateDistance, availableNow, directBookingConfigured);
    }

    private static String normalizeBookingMode(String bookingMode) {
        if (bookingMode == null || bookingMode.isBlank()) {
            return "INSTANT";
        }
        String normalized = bookingMode.trim().toUpperCase(Locale.ROOT);
        if (!Set.of("INSTANT", "SCHEDULED").contains(normalized)) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_BOOKING_MODE",
                    "bookingMode must be INSTANT or SCHEDULED");
        }
        return normalized;
    }

    private static void validateRequest(long categoryId, long taskId, BigDecimal latitude,
            BigDecimal longitude, int page, int size) {
        if (categoryId <= 0) throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_CATEGORY", "A valid category ID is required");
        if (taskId <= 0) throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_TASK_SELECTION", "A valid task ID is required");
        if (latitude == null || longitude == null || latitude.abs().compareTo(BigDecimal.valueOf(90)) > 0
                || longitude.abs().compareTo(BigDecimal.valueOf(180)) > 0
                || latitude.precision() > 32 || longitude.precision() > 32
                || Math.abs((long) latitude.scale()) > 32 || Math.abs((long) longitude.scale()) > 32) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_SERVICE_LOCATION", "Valid service coordinates are required");
        }
        if (page < 0) throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_PAGE", "Page must not be negative");
        if (size < 1 || size > 100) throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_SIZE", "Size must be between 1 and 100");
    }
}
