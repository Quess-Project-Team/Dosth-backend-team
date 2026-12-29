package com.dosth.backend.service;

import com.dosth.backend.config.HelperWorkflowProperties;
import com.dosth.backend.config.ScheduledFulfilmentProperties;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import static com.dosth.backend.repository.HelperBookingRepository.at;

/** Central policy for preserving the lead-in interval before accepted scheduled work. */
@Service
public class ScheduledAvailabilityProtection {
    private final JdbcTemplate jdbc;
    private final HelperWorkflowProperties workflow;
    private final ScheduledFulfilmentProperties scheduled;

    public ScheduledAvailabilityProtection(JdbcTemplate jdbc, HelperWorkflowProperties workflow,
            ScheduledFulfilmentProperties scheduled) {
        this.jdbc = jdbc;
        this.workflow = workflow;
        this.scheduled = scheduled;
    }

    public boolean enabled() {
        return workflow.enabled() && scheduled.enabled();
    }

    /**
     * Returns helpers whose proposed service completion leaves the effective protected gap
     * before every later accepted scheduled assignment. Existing reservation checks remain
     * responsible for overlaps and commitments that occur before the proposed job.
     */
    public Set<Long> available(Collection<Long> helpers, Long excludedBookingId,
            Instant proposedStart, Instant proposedServiceEnd) {
        if (helpers == null || helpers.isEmpty()) return Set.of();
        if (proposedStart == null || proposedServiceEnd == null || proposedServiceEnd.isBefore(proposedStart))
            throw new IllegalArgumentException("A valid proposed service interval is required");
        Set<Long> candidates = new HashSet<>(helpers);
        if (candidates.contains(null) || candidates.stream().anyMatch(id -> id <= 0))
            throw new IllegalArgumentException("Helper IDs must be positive");
        if (!enabled()) return Set.copyOf(candidates);

        Duration effectiveGap = effectiveGap(workflow.travelBuffer(), scheduled.preServiceBuffer());
        Instant protectedUntil = proposedServiceEnd.plus(effectiveGap);
        String values = String.join(",", java.util.Collections.nCopies(candidates.size(), "(?::bigint)"));
        List<Object> args = new ArrayList<>(candidates.size() + 4);
        args.addAll(candidates);
        args.add(excludedBookingId);
        args.add(excludedBookingId);
        args.add(at(proposedStart));
        args.add(at(protectedUntil));
        return new HashSet<>(jdbc.query("""
                WITH candidates(helper_id) AS (VALUES %s)
                SELECT c.helper_id FROM candidates c
                WHERE NOT EXISTS (
                    SELECT 1 FROM bookings x
                    WHERE x.helper_id=c.helper_id
                      AND (?::bigint IS NULL OR x.id<>?)
                      AND x.booking_type='SCHEDULED'
                      AND x.status IN ('ASSIGNED','EN_ROUTE','STARTED')
                      AND x.scheduled_at>?
                      AND x.scheduled_at<?
                )
                """.formatted(values), (r, n) -> r.getLong(1), args.toArray()));
    }

    public boolean available(long helperId, Long excludedBookingId,
            Instant proposedStart, Instant proposedServiceEnd) {
        return available(List.of(helperId), excludedBookingId, proposedStart, proposedServiceEnd).contains(helperId);
    }

    static Duration effectiveGap(Duration travelBuffer, Duration preServiceBuffer) {
        if (travelBuffer == null || preServiceBuffer == null || travelBuffer.isNegative()
                || preServiceBuffer.isNegative()) {
            throw new IllegalArgumentException("Availability buffers must be non-negative");
        }
        return travelBuffer.compareTo(preServiceBuffer) >= 0 ? travelBuffer : preServiceBuffer;
    }
}
