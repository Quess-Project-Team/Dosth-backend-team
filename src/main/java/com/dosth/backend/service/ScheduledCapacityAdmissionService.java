package com.dosth.backend.service;

import com.dosth.backend.common.exception.ApiException;
import com.dosth.backend.config.HelperWorkflowProperties;
import com.dosth.backend.config.ScheduledFulfilmentProperties;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import static com.dosth.backend.repository.HelperBookingRepository.at;

/** Serializes admission only across helpers that can serve the same future interval. */
@Service
@ConditionalOnProperty(name="scheduled-fulfilment.enabled",havingValue="true")
public class ScheduledCapacityAdmissionService {
    private final JdbcTemplate jdbc;
    private final ScheduledCapacityEstimator estimator;
    private final ScheduledFulfilmentProperties policy;
    private final HelperWorkflowProperties helperPolicy;
    private final Clock clock;
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    private ScheduledFulfilmentMetrics metrics;

    public ScheduledCapacityAdmissionService(JdbcTemplate jdbc, ScheduledCapacityEstimator estimator,
            ScheduledFulfilmentProperties policy, HelperWorkflowProperties helperPolicy,
            @Qualifier("helperMobileClock") Clock clock) {
        this.jdbc = jdbc;
        this.estimator = estimator;
        this.policy = policy;
        this.helperPolicy = helperPolicy;
        this.clock=clock;
    }

    @Transactional(propagation=Propagation.MANDATORY)
    public void admit(long bookingId, Instant now) {
        var beforeLock = readBooking(bookingId, false);
        if (!"SCHEDULED".equals(beforeLock.bookingType())) return;
        var initial = estimate(beforeLock, now, null);
        if (initial.eligibleHelperIds().isEmpty()) {if(metrics!=null)metrics.record(ScheduledFulfilmentMetrics.Stage.CAPACITY,ScheduledFulfilmentMetrics.Outcome.REJECTED);throw unavailable();}
        String placeholders = String.join(",", java.util.Collections.nCopies(initial.eligibleHelperIds().size(), "?"));
        jdbc.query("SELECT user_id FROM helper_profiles WHERE user_id IN (" + placeholders + ") ORDER BY user_id FOR UPDATE",
                (r,n)->r.getLong(1), initial.eligibleHelperIds().toArray());

        var booking = readBooking(bookingId, true);
        if (!"SEARCHING".equals(booking.status()) || !"SCHEDULED".equals(booking.bookingType())) return;
        var capacity = estimate(booking, now, bookingId);
        if (capacity.reservableHelpers() == 0 || searchingDemand(booking, capacity.eligibleHelperIds(), now) >= capacity.reservableHelpers()) {
            if(metrics!=null)metrics.record(ScheduledFulfilmentMetrics.Stage.CAPACITY,ScheduledFulfilmentMetrics.Outcome.REJECTED);
            throw unavailable();
        }
        int held=jdbc.update("""
                INSERT INTO scheduled_capacity_holds(booking_id,category_id,service_location,occupied_start,occupied_end,status,expires_at)
                SELECT id,category_id,service_location,scheduled_at,?,'ACTIVE',?
                FROM bookings WHERE id=? AND booking_type='SCHEDULED'
                ON CONFLICT(booking_id) DO UPDATE SET category_id=excluded.category_id,service_location=excluded.service_location,
                    occupied_start=excluded.occupied_start,occupied_end=excluded.occupied_end,status='ACTIVE',expires_at=excluded.expires_at,updated_at=?
                """, at(capacity.occupiedEnd()), at(now.plus(policy.capacityHoldTtl())), bookingId, at(now));
        if(held!=1)throw unavailable();
        if(metrics!=null)metrics.record(ScheduledFulfilmentMetrics.Stage.CAPACITY,ScheduledFulfilmentMetrics.Outcome.ADMITTED);
    }

    @Transactional
    public int renewDue(Instant now, int limit) {
        if (limit < 1 || limit > 500) throw new IllegalArgumentException("Invalid renewal batch size");
        Instant renewalCutoff=now.plus(policy.renewalInterval());
        return jdbc.update("""
                UPDATE scheduled_capacity_holds h SET expires_at=?,updated_at=?
                FROM bookings b WHERE b.id=h.booking_id AND h.status='ACTIVE' AND h.expires_at<=?
                  AND b.booking_type='SCHEDULED' AND b.status='SEARCHING' AND b.scheduled_at>?
                  AND h.booking_id IN (SELECT x.booking_id FROM scheduled_capacity_holds x
                      WHERE x.status='ACTIVE' AND x.expires_at<=? ORDER BY x.expires_at,x.booking_id LIMIT ? FOR UPDATE SKIP LOCKED)
                """, at(now.plus(policy.capacityHoldTtl())), at(now), at(renewalCutoff), at(now), at(renewalCutoff), limit);
    }

    /** Renews active scheduled search holds before their ten-minute expiry, including after worker restarts. */
    @Scheduled(initialDelayString="${helper.workflows.recovery-delay-ms:10000}",fixedDelayString="${helper.workflows.recovery-delay-ms:10000}")
    @Transactional
    public void renewCapacityHolds(){renewDue(clock.instant(),500);}

    @Transactional(propagation=Propagation.MANDATORY)
    public void convertToAssignment(long bookingId,long helperId,Instant now) {
        int converted=jdbc.update("""
                UPDATE scheduled_capacity_holds h SET status='CONVERTED',expires_at=?,updated_at=?
                FROM bookings b JOIN helper_booking_reservations r ON r.booking_id=b.id AND r.released_at IS NULL
                WHERE h.booking_id=b.id AND b.id=? AND b.booking_type='SCHEDULED' AND b.status='ASSIGNED'
                  AND b.helper_id=? AND r.helper_id=? AND h.status='ACTIVE'
                """,at(now.plus(policy.capacityHoldTtl())),at(now),bookingId,helperId,helperId);
        if(converted==1) return;
        int inserted=jdbc.update("""
                INSERT INTO scheduled_capacity_holds(booking_id,category_id,service_location,occupied_start,occupied_end,status,expires_at)
                SELECT b.id,b.category_id,b.service_location,r.occupied_start,r.occupied_end,'CONVERTED',?
                FROM bookings b JOIN helper_booking_reservations r ON r.booking_id=b.id AND r.released_at IS NULL
                WHERE b.id=? AND b.booking_type='SCHEDULED' AND b.status='ASSIGNED' AND b.helper_id=? AND r.helper_id=?
                ON CONFLICT(booking_id) DO NOTHING
                """,at(now.plus(policy.capacityHoldTtl())),bookingId,helperId,helperId);
        if(inserted==1) return;
        boolean alreadyConverted=Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT EXISTS(SELECT 1 FROM scheduled_capacity_holds h JOIN bookings b ON b.id=h.booking_id
                    JOIN helper_booking_reservations r ON r.booking_id=b.id AND r.released_at IS NULL
                    WHERE h.booking_id=? AND h.status='CONVERTED' AND b.helper_id=? AND r.helper_id=?)
                """,Boolean.class,bookingId,helperId,helperId));
        if(!alreadyConverted) throw new com.dosth.backend.common.exception.ApiException(HttpStatus.CONFLICT,
                "SCHEDULED_RESERVATION_REQUIRED","A durable future reservation is required before confirming assignment");
    }

    private int searchingDemand(BookingData booking, List<Long> candidates, Instant now) {
        if (candidates.isEmpty()) return 0;
        String ids = String.join(",", java.util.Collections.nCopies(candidates.size(), "(?::bigint)"));
        List<Object> args = new java.util.ArrayList<>(candidates);
        args.add(booking.id()); args.add(at(booking.occupiedEnd(helperPolicy.travelBuffer())));
        args.add(helperPolicy.travelBuffer().toSeconds()); args.add(at(booking.scheduledAt()));
        args.add(helperPolicy.travelBuffer().toSeconds());
        return jdbc.queryForObject("""
                WITH candidates(helper_id) AS (VALUES %s)
                SELECT count(*) FROM bookings b
                WHERE b.id<>? AND b.booking_type='SCHEDULED' AND b.status='SEARCHING' AND b.scheduled_at IS NOT NULL
                  AND b.scheduled_at<? AND b.scheduled_at+(b.estimated_hours*3600+?)*interval '1 second'>?
                  AND EXISTS(SELECT 1 FROM candidates c JOIN helper_categories hc ON hc.helper_id=c.helper_id
                      JOIN helper_service_areas a ON a.helper_id=c.helper_id AND a.active
                      WHERE hc.category_id=b.category_id AND a.valid_from<=b.scheduled_at
                        AND (a.valid_until IS NULL OR a.valid_until>=b.scheduled_at)
                        AND ST_DWithin(a.center,b.service_location,a.radius_meters)
                        AND (NOT EXISTS(SELECT 1 FROM helper_scheduling_preferences p WHERE p.helper_id=c.helper_id AND p.availability_configured)
                             OR EXISTS(SELECT 1 FROM helper_availability_windows w WHERE w.helper_id=c.helper_id
                                 AND w.starts_at<=b.scheduled_at AND w.ends_at>=b.scheduled_at+(b.estimated_hours*3600+?)*interval '1 second')))
                """.formatted(ids), Integer.class, args.toArray());
    }

    private ScheduledCapacityEstimator.Estimate estimate(BookingData b, Instant now, Long excluded) {
        return estimator.estimate(b.categoryId(), b.latitude(), b.longitude(), b.scheduledAt(), b.estimatedHours(), now, excluded);
    }

    private BookingData readBooking(long id, boolean lock) {
        return jdbc.query("SELECT id,category_id,booking_type::text,status::text,ST_Y(service_location::geometry),ST_X(service_location::geometry),scheduled_at,estimated_hours FROM bookings WHERE id=?"+(lock?" FOR UPDATE":""),
                (r,n)->new BookingData(r.getLong(1),r.getLong(2),r.getString(3),r.getString(4),r.getDouble(5),r.getDouble(6),
                        r.getObject(7,OffsetDateTime.class).toInstant(),r.getBigDecimal(8)),id).stream().findFirst()
                .orElseThrow(()->new ApiException(HttpStatus.NOT_FOUND,"BOOKING_NOT_FOUND","Booking not found"));
    }

    private ApiException unavailable() {
        return new ApiException(HttpStatus.CONFLICT,"SCHEDULED_CAPACITY_UNAVAILABLE",
                "There is not enough eligible future service capacity for this time and location");
    }

    private record BookingData(long id,long categoryId,String bookingType,String status,double latitude,double longitude,
            Instant scheduledAt,BigDecimal estimatedHours) {
        Instant occupiedEnd(java.time.Duration travelBuffer) { return scheduledAt.plusSeconds(estimatedHours
                .multiply(BigDecimal.valueOf(3600)).setScale(0,java.math.RoundingMode.CEILING).longValueExact())
                .plus(travelBuffer); }
    }
}
