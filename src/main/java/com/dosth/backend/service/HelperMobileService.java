package com.dosth.backend.service;

import com.dosth.backend.common.exception.ApiException;
import com.dosth.backend.config.HelperMobileProperties;
import com.dosth.backend.dto.ApiFieldError;
import com.dosth.backend.dto.HelperMobileDtos.*;
import com.dosth.backend.repository.HelperCategoryRepository;
import com.dosth.backend.repository.HelperMobileRepository;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
public class HelperMobileService {
    private final HelperMobileActor actors;
    private final HelperMobileRepository repository;
    private final HelperCategoryRepository categoryRepository;
    private final AdminAuditLogService auditLogService;
    private final HelperEligibilityService eligibility;
    private final HelperMobilePresenceStore presence;
    private final HelperMobileProperties properties;
    private final Clock clock;
    private final EarningsService postedEarnings;
    private final String reportingZone;

    public HelperMobileService(HelperMobileActor actors, HelperMobileRepository repository,
            HelperCategoryRepository categoryRepository, AdminAuditLogService auditLogService,
            HelperEligibilityService eligibility, HelperMobilePresenceStore presence,
            HelperMobileProperties properties, @Qualifier("helperMobileClock") Clock clock,
            EarningsService postedEarnings, @Value("${helper.reporting.zone:UTC}") String reportingZone) {
        this.actors = actors; this.repository = repository;
        this.categoryRepository = categoryRepository; this.auditLogService = auditLogService;
        this.eligibility = eligibility;
        this.presence = presence; this.properties = properties; this.clock = clock;
        this.postedEarnings=postedEarnings; this.reportingZone=reportingZone;
    }

    @Transactional
    public Profile profile(Authentication auth) {
        return repository.profile(actors.requireHelper(auth, false));
    }

    @Transactional
    public Profile updateProfile(Authentication auth, ProfileUpdate request) {
        long id = actors.requireHelper(auth, true);
        repository.updateDisplayName(id, request.fullName().trim());
        return repository.profile(id);
    }

    @Transactional
    public Categories categories(Authentication auth) {
        long id = actors.requireOperationalHelper(auth, false);
        return new Categories(
                categoryRepository.activeOrderedByDisplayOrder(),
                categoryRepository.selected(id)
        );
    }

    @Transactional
    public Profile updateCategories(Authentication auth, CategoriesUpdate request) {
        // Lock order: (helper_profiles, users) FOR UPDATE FIRST, then sorted categories FOR SHARE, then helper_job_offers LAST (no booking locks).
        long id = actors.requireOperationalHelper(auth, true);
        if (request == null || request.categoryIds() == null || request.categoryIds().isEmpty()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", "Request validation failed",
                    List.of(new ApiFieldError("category_ids", "At least one active category is required")));
        }
        if (request.categoryIds().size() > 100) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", "Request validation failed",
                    List.of(new ApiFieldError("category_ids", "Select up to 100 categories")));
        }
        List<Long> sortedRequested = request.categoryIds().stream().distinct().sorted().toList();
        if (sortedRequested.size() != request.categoryIds().size()
                || sortedRequested.stream().anyMatch(catId -> catId == null || catId <= 0)) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", "Request validation failed",
                    List.of(new ApiFieldError("category_ids", "Positive unique category IDs are required")));
        }

        for (Long categoryId : sortedRequested) {
            if (!categoryRepository.lockActive(categoryId)) {
                throw new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", "Request validation failed",
                        List.of(new ApiFieldError("category_ids", "One or more selected categories are unavailable or inactive")));
            }
        }

        List<Long> currentIds = categoryRepository.selectedIds(id);
        Set<Long> currentSet = new LinkedHashSet<>(currentIds);
        Set<Long> requestedSet = new LinkedHashSet<>(sortedRequested);
        if (currentSet.equals(requestedSet)) {
            return repository.profile(id);
        }

        List<Long> added = sortedRequested.stream().filter(catId -> !currentSet.contains(catId)).toList();
        List<Long> removed = currentIds.stream().filter(catId -> !requestedSet.contains(catId)).toList();

        if (!removed.isEmpty()) {
            categoryRepository.removeCategories(id, removed);
        }
        if (!added.isEmpty()) {
            categoryRepository.addCategories(id, added);
        }

        int withdrawnOffers = repository.withdrawPendingOffersForCategories(id, removed, clock.instant());

        Map<String, Object> metadata = new LinkedHashMap<>();
        metadata.put("added", added);
        metadata.put("removed", removed);
        metadata.put("categoryIds", sortedRequested);
        metadata.put("withdrawnOffers", withdrawnOffers);
        auditLogService.logAction(id, "HELPER_SELF_CATEGORIES_UPDATED", "HELPER", id, metadata);

        return repository.profile(id);
    }

    @Transactional(isolation = Isolation.REPEATABLE_READ)
    public Dashboard dashboard(Authentication auth) {
        long id = actors.requireOperationalHelper(auth, false);
        return new Dashboard(repository.profile(id), availability(id, clock.instant(), true),
                repository.completedJobs(id), repository.activeBookingCount(id), repository.activeBookings(id),
                repository.earnings(id, null, null, 0, 1).totals(),
                postedEarnings.getHelperEarnings(id,0,1,null,null,"TODAY",reportingZone),clock.instant());
    }

    @Transactional
    public Availability setAvailability(Authentication auth, AvailabilityRequest request) {
        // An existing lease may always be stopped by an otherwise active Helper account.
        long id = Boolean.TRUE.equals(request.online())
                ? actors.requireOperationalHelper(auth, true) : actors.requireHelper(auth, true);
        Instant now = clock.instant();
        if (Boolean.TRUE.equals(request.online())) {
            requireEligible(id);
            presence.online(id, now);
        } else {
            presence.offline(id);
        }
        // Going offline only stops availability. It does not cancel or mutate assigned bookings.
        return availability(id, now, false);
    }

    @Transactional
    public Availability updateLocation(Authentication auth, LocationRequest request) {
        long id = actors.requireOperationalHelper(auth, true);
        requireEligible(id);
        Instant now = clock.instant();
        if (request.capturedAt().isAfter(now) || !request.capturedAt().plus(properties.locationMaxAge()).isAfter(now)) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "STALE_LOCATION", "Location must be recent and must not be in the future",
                    List.of(new ApiFieldError("captured_at", "Use a recent device capture timestamp")));
        }
        var current = presence.read(id, now);
        if (!current.online()) throw new ApiException(HttpStatus.CONFLICT, "HELPER_OFFLINE", "Go online before sending a location");
        if (current.location() != null && request.capturedAt().isBefore(current.location().capturedAt())) {
            throw new ApiException(HttpStatus.CONFLICT, "STALE_LOCATION", "A newer location has already been received");
        }
        repository.locationSnapshot(id, request, now, properties.locationSnapshotInterval().toSeconds());
        // Atomic online/ordering/expiry checks in Redis; failure rolls back the PostgreSQL snapshot.
        presence.location(id, request, now);
        return availability(id, now, false);
    }

    @Transactional(isolation = Isolation.REPEATABLE_READ)
    public EarningsPage earnings(Authentication auth, LocalDate from, LocalDate to, int page, int size) {
        long id = actors.requireOperationalHelper(auth, false);
        if (page < 0 || size < 1 || size > 100 || (from != null && to != null && from.isAfter(to))
                || (to != null && to.equals(LocalDate.MAX))) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", "Use page >= 0, size 1-100 and a valid date range");
        }
        OffsetDateTime start = from == null ? null : from.atStartOfDay().atOffset(ZoneOffset.UTC);
        OffsetDateTime end = to == null ? null : to.plusDays(1).atStartOfDay().atOffset(ZoneOffset.UTC);
        return repository.earnings(id, start, end, page, size);
    }

    private void requireEligible(long id) {
        var reasons=operationalReasons(id);
        if (!reasons.isEmpty()) throw new ApiException(HttpStatus.FORBIDDEN, "HELPER_NOT_ELIGIBLE",
                "Approved KYC, usable approved documents and an active selected category are required",
                List.of(new ApiFieldError("eligibility", String.join(", ", reasons))));
    }

    private List<String> operationalReasons(long id){
        var reasons=new java.util.ArrayList<>(eligibility.check(id).reasons());
        if(!repository.hasActiveCategory(id))reasons.add("NO_ACTIVE_CATEGORY");
        return List.copyOf(reasons);
    }
    private Availability state(String status,boolean eligible,List<String> reasons,Instant expiry,boolean fresh,Location location,Instant now){
        return new Availability(status,eligible,reasons,expiry,fresh,location,now,properties.presenceTtl().toSeconds(),properties.locationMaxAge().toSeconds());
    }

    private Availability availability(long id, Instant now, boolean tolerateRedisFailure) {
        var reasons=operationalReasons(id);
        if (!reasons.isEmpty()) return state("OFFLINE", false, reasons, null, false, null,now);
        try {
            var state = presence.read(id, now);
            boolean fresh = state.online() && state.location() != null && state.location().freshUntil().isAfter(now);
            return state(state.online() ? "ONLINE" : "OFFLINE", true, List.of(), state.expiresAt(),
                    fresh, fresh ? state.location() : null,now);
        } catch (ApiException e) {
            if (!tolerateRedisFailure) throw e;
            return state("UNAVAILABLE", true, List.of("PRESENCE_UNAVAILABLE"), null, false, null,now);
        }
    }
}
