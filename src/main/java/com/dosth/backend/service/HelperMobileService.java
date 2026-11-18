package com.dosth.backend.service;

import com.dosth.backend.common.exception.ApiException;
import com.dosth.backend.config.HelperMobileProperties;
import com.dosth.backend.dto.ApiFieldError;
import com.dosth.backend.dto.HelperMobileDtos.*;
import com.dosth.backend.repository.HelperMobileRepository;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class HelperMobileService {
    private final HelperMobileActor actors;
    private final HelperMobileRepository repository;
    private final HelperEligibilityService eligibility;
    private final HelperMobilePresenceStore presence;
    private final HelperMobileProperties properties;
    private final Clock clock;

    public HelperMobileService(HelperMobileActor actors, HelperMobileRepository repository,
            HelperEligibilityService eligibility, HelperMobilePresenceStore presence,
            HelperMobileProperties properties, @Qualifier("helperMobileClock") Clock clock) {
        this.actors = actors; this.repository = repository; this.eligibility = eligibility;
        this.presence = presence; this.properties = properties; this.clock = clock;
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
    public Availability setAvailability(Authentication auth, AvailabilityRequest request) {
        long id = actors.requireHelper(auth, true);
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
        long id = actors.requireHelper(auth, true);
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

    private void requireEligible(long id) {
        var result = eligibility.check(id);
        if (!result.eligible()) throw new ApiException(HttpStatus.FORBIDDEN, "HELPER_NOT_ELIGIBLE",
                "Approved KYC and usable approved documents are required to become available",
                List.of(new ApiFieldError("eligibility", String.join(", ", result.reasons()))));
    }

    private Availability availability(long id, Instant now, boolean tolerateRedisFailure) {
        var result = eligibility.check(id);
        if (!result.eligible()) return new Availability("OFFLINE", false, result.reasons(), null, false, null);
        try {
            var state = presence.read(id, now);
            boolean fresh = state.online() && state.location() != null && state.location().freshUntil().isAfter(now);
            return new Availability(state.online() ? "ONLINE" : "OFFLINE", true, List.of(), state.expiresAt(),
                    fresh, fresh ? state.location() : null);
        } catch (ApiException e) {
            if (!tolerateRedisFailure) throw e;
            return new Availability("UNAVAILABLE", true, List.of("PRESENCE_UNAVAILABLE"), null, false, null);
        }
    }
}
