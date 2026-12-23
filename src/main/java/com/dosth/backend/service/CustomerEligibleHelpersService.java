package com.dosth.backend.service;

import com.dosth.backend.common.exception.ApiException;
import com.dosth.backend.config.HelperMobileProperties;
import com.dosth.backend.dto.CustomerMobileDtos.CustomerPageResponse;
import com.dosth.backend.dto.CustomerEligibleHelperDtos.EligibleHelper;
import com.dosth.backend.dto.ProfilePictureUrls;
import com.dosth.backend.dynamic.DirectBookingEligibility;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.core.env.Environment;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Service-wise customer discovery using the same server-side rules as direct booking. */
@Service
public class CustomerEligibleHelpersService {
    private static final int CANDIDATE_BATCH_SIZE = 250;
    private static final int MAX_RESULT_WINDOW = 10_000;
    private static final Comparator<Ranked> RANKING = Comparator.comparingDouble(Ranked::exactDistanceMeters)
            .thenComparingLong(value -> value.candidate().helperId());

    private record ServiceSelection(long configurationId, boolean supportsInstant) {}
    private record Candidate(long helperId, String displayName, String photoObjectKey, String photoMediaType,
            long photoSizeBytes, String photoSha256, BigDecimal rating, int reviewCount) {}
    private record Ranked(Candidate candidate, double exactDistanceMeters) {}

    private final JdbcTemplate jdbc;
    private final HelperEligibilityService helperEligibility;
    private final HelperMobilePresenceStore presence;
    private final DirectBookingEligibility directEligibility;
    private final HelperMobileProperties mobile;
    private final Environment environment;
    private final Clock clock;

    public CustomerEligibleHelpersService(JdbcTemplate jdbc, HelperEligibilityService helperEligibility,
            HelperMobilePresenceStore presence, DirectBookingEligibility directEligibility,
            HelperMobileProperties mobile, Environment environment,
            @Qualifier("helperMobileClock") Clock clock) {
        this.jdbc = jdbc;
        this.helperEligibility = helperEligibility;
        this.presence = presence;
        this.directEligibility = directEligibility;
        this.mobile = mobile;
        this.environment = environment;
        this.clock = clock;
    }

    @Transactional(readOnly = true, isolation = org.springframework.transaction.annotation.Isolation.REPEATABLE_READ)
    public CustomerPageResponse<EligibleHelper> list(long customerId, long categoryId, long taskId,
            BigDecimal latitude, BigDecimal longitude, int page, int size) {
        validateRequest(categoryId, taskId, latitude, longitude, page, size);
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

        Instant now = clock.instant();
        List<ServiceSelection> services = jdbc.query("""
                SELECT sc.id AS configuration_id,r.supports_instant
                FROM service_configurations sc
                JOIN service_configuration_revisions r ON r.id=sc.published_revision_id
                    AND r.configuration_id=sc.id AND r.state='PUBLISHED'
                    AND (r.effective_from IS NULL OR r.effective_from<=?::timestamptz)
                    AND (r.effective_until IS NULL OR r.effective_until>?::timestamptz)
                JOIN tasks t ON t.id=sc.task_id AND t.id=? AND t.category_id=? AND t.active
                JOIN categories c ON c.id=t.category_id AND c.active
                WHERE sc.active
                ORDER BY sc.id
                """, (rs, row) -> new ServiceSelection(rs.getLong("configuration_id"),
                        rs.getBoolean("supports_instant")),
                now.toString(), now.toString(), taskId, categoryId);
        if (services.isEmpty()) throw new ApiException(HttpStatus.NOT_FOUND, "SERVICE_CONFIGURATION_NOT_FOUND",
                "Published service configuration unavailable");
        if (services.size() != 1) throw new IllegalStateException("Multiple current published configurations for one task");
        ServiceSelection service = services.getFirst();
        if (!service.supportsInstant()) throw new ApiException(HttpStatus.CONFLICT, "DIRECT_BOOKING_UNAVAILABLE",
                "This task is not currently available for instant direct booking");

        int resultWindow = (int) Math.min(offset + size, MAX_RESULT_WINDOW);
        PriorityQueue<Ranked> best = new PriorityQueue<>(resultWindow, RANKING.reversed());
        long[] total = {0};
        long lastHelperId = 0;
        while (true) {
            List<Candidate> batch = candidates(categoryId, taskId, service.configurationId(), now, lastHelperId);
            if (batch.isEmpty()) break;
            lastHelperId = batch.getLast().helperId();
            addEligible(batch, categoryId, taskId, service.configurationId(), latitude, longitude, now,
                    best, total, resultWindow);
            if (batch.size() < CANDIDATE_BATCH_SIZE) break;
        }

        List<Ranked> retained = best.stream().sorted(RANKING).toList();
        long accessible = Math.min(total[0], MAX_RESULT_WINDOW);
        int from = (int) Math.min(accessible, offset);
        int to = (int) Math.min(accessible, offset + size);
        List<EligibleHelper> content = retained.subList(from, to).stream()
                .map(CustomerEligibleHelpersService::response).toList();
        int totalPages = (int) ((accessible + size - 1) / size);
        return new CustomerPageResponse<>(content, page, size, total[0], totalPages,
                page == 0, page >= totalPages - 1);
    }

    private List<Candidate> candidates(long categoryId, long taskId, long configurationId, Instant now, long lastHelperId) {
        return jdbc.query("""
                SELECT hp.user_id AS helper_id,hp.full_name,hp.photo_object_key,hp.photo_media_type,
                       hp.photo_size_bytes,hp.photo_sha256,hp.rating_average,hp.rating_count
                FROM helper_categories hc
                JOIN categories c ON c.id=hc.category_id AND c.id=? AND c.active
                JOIN tasks t ON t.id=? AND t.category_id=c.id AND t.active
                JOIN service_configurations sc ON sc.task_id=t.id AND sc.id=? AND sc.active
                JOIN service_configuration_revisions r ON r.id=sc.published_revision_id
                    AND r.configuration_id=sc.id AND r.state='PUBLISHED' AND r.supports_instant
                    AND (r.effective_from IS NULL OR r.effective_from<=?::timestamptz)
                    AND (r.effective_until IS NULL OR r.effective_until>?::timestamptz)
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
                }, categoryId, taskId, configurationId, now.toString(), now.toString(), lastHelperId,
                CANDIDATE_BATCH_SIZE);
    }

    private void addEligible(List<Candidate> candidates, long categoryId, long taskId, long configurationId,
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
            if (location.capturedAt().isAfter(now) || !location.freshUntil().isAfter(now)
                    || location.capturedAt().plus(mobile.locationMaxAge()).isBefore(now)) continue;
            located.add(new DirectBookingEligibility.LiveCandidate(candidate.helperId(),
                    location.latitude(), location.longitude()));
        }
        if (located.isEmpty()) return;

        Map<Long, Candidate> byId = candidates.stream().collect(java.util.stream.Collectors.toMap(
                Candidate::helperId, candidate -> candidate));
        for (DirectBookingEligibility.CandidateDecision decision : directEligibility.evaluateCandidates(
                located, categoryId, taskId, configurationId, latitude, longitude, null, now)) {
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

    private static EligibleHelper response(Ranked ranked) {
        Candidate candidate = ranked.candidate();
        boolean completePicture = candidate.photoSizeBytes() > 0 && candidate.photoObjectKey() != null
                && candidate.photoMediaType() != null;
        String version = completePicture ? ProfilePictureUrls.versionToken(candidate.photoSha256()) : null;
        String url = version == null ? null : ProfilePictureUrls.publicHelperPicture(candidate.helperId(), candidate.photoSha256());
        long approximateDistance = Math.max(0, Math.round(ranked.exactDistanceMeters() / 100.0) * 100);
        return new EligibleHelper(candidate.helperId(), candidate.displayName(), url, version,
                candidate.rating(), candidate.reviewCount(), approximateDistance, true, true);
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
