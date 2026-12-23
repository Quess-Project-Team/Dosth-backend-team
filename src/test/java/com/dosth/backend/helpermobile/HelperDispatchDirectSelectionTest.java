package com.dosth.backend.helpermobile;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.dosth.backend.config.HelperWorkflowProperties;
import com.dosth.backend.dynamic.DirectBookingEligibility;
import com.dosth.backend.dto.HelperWorkflowDtos.Booking;
import com.dosth.backend.repository.HelperBookingRepository;
import com.dosth.backend.service.*;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.util.ReflectionTestUtils;

/** Direct dispatch orchestration only; all persistence and service dependencies are mocked. */
class HelperDispatchDirectSelectionTest {
    private final Instant now = Instant.parse("2026-12-21T09:00:00Z");
    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final HelperBookingRepository bookings = mock(HelperBookingRepository.class);
    private final HelperNearbyService nearby = mock(HelperNearbyService.class);
    private final HelperSchedulingService schedules = mock(HelperSchedulingService.class);
    private final HelperWorkflowEvents events = mock(HelperWorkflowEvents.class);
    private final DirectBookingEligibility eligibility = mock(DirectBookingEligibility.class);
    private final Booking booking = new Booking(1, 2, null, 9, "Synthetic", "INSTANT", "SEARCHING",
            "Synthetic", 20, 85, null, BigDecimal.ONE, BigDecimal.TEN, null, null);
    private final HelperDispatchService dispatch = new HelperDispatchService(jdbc, bookings, nearby, schedules,
            mock(HelperMobileActor.class), mock(HelperEligibilityService.class), mock(HelperMobilePresenceStore.class),
            events, new HelperWorkflowProperties(true, true, 5000, 2, 3, 2, Duration.ofSeconds(60),
                    Duration.ofMinutes(15), Duration.ofHours(24), Duration.ofMinutes(5), 120, 5, false),
            Clock.fixed(now, ZoneOffset.UTC), mock(HelperBookingReadSupport.class));

    @BeforeEach void setup() {
        ReflectionTestUtils.setField(dispatch, "directEligibility", eligibility);
        when(bookings.find(1, false)).thenReturn(booking);
        when(bookings.find(1, true)).thenReturn(booking);
        when(jdbc.queryForObject(contains("assignment_mode='DIRECT'"), eq(Boolean.class), eq(1L))).thenReturn(true);
        when(jdbc.queryForList(contains("SELECT selected_helper_id"), eq(1L)))
                .thenReturn(List.of(Map.of("selected_helper_id", 91L)));
        when(jdbc.queryForList(contains("SELECT t.id AS task_id"), eq(now.toString()), eq(now.toString()), eq(1L), eq(9L)))
                .thenReturn(List.of(Map.of("task_id", 11L, "configuration_id", 19L)));
        when(jdbc.queryForObject(contains("status='OPEN'"), eq(Boolean.class), eq(1L))).thenReturn(false);
        when(jdbc.queryForObject(contains("SELECT EXISTS(SELECT 1 FROM helper_dispatch_attempts WHERE booking_id=?)"),
                eq(Boolean.class), eq(1L))).thenReturn(false);
        when(jdbc.queryForObject(contains("VALUES (?,1,?,'OPEN',?,true,true) RETURNING id"), eq(Long.class),
                eq(1L), eq(5000d), any(OffsetDateTime.class))).thenReturn(40L);
    }

    @Test void createsOneOfferForQuotedHelperAndTimeoutNeverStartsAutomaticSearch() {
        dispatch.dispatch(1);
        verify(eligibility).requireEligible(eq(91L), eq(9L), eq(11L), eq(Long.valueOf(19L)), any(), any(), eq(BigDecimal.ONE), eq(now));
        verify(jdbc).update(contains("INSERT INTO helper_job_offers"), eq(40L), eq(1L), eq(91L),
                any(OffsetDateTime.class), any(OffsetDateTime.class));
        verify(events).emit(1L, 91L, "dispatch.request", now);
        verify(nearby, never()).search(anyLong(), anyDouble(), anyDouble(), anyDouble(), anyInt(), anySet(), any());

        when(jdbc.update(contains("UPDATE helper_dispatch_attempts SET status='EXPIRED'"), eq(1L),
                any(OffsetDateTime.class), any(OffsetDateTime.class))).thenReturn(1);
        dispatch.timeout(1);
        verify(events, never()).emit(eq(1L), isNull(), eq("dispatch.work"), any(Instant.class));
        verify(events).emit(1L, 2L, "booking.no_helper", now);
        assertThat(booking.helperId()).isNull();
    }

    @Test void createsExclusiveOfferWhenNoPublishedConfigurationExists() {
        java.util.Map<String, Object> fallbackRow = new java.util.HashMap<>();
        fallbackRow.put("task_id", 11L);
        fallbackRow.put("configuration_id", null);
        when(jdbc.queryForList(contains("SELECT t.id AS task_id"), eq(now.toString()), eq(now.toString()), eq(1L), eq(9L)))
                .thenReturn(List.of(fallbackRow));

        dispatch.dispatch(1);
        verify(eligibility).requireEligible(eq(91L), eq(9L), eq(11L), isNull(), any(), any(), eq(BigDecimal.ONE), eq(now));
        verify(jdbc).update(contains("INSERT INTO helper_job_offers"), eq(40L), eq(1L), eq(91L),
                any(OffsetDateTime.class), any(OffsetDateTime.class));
        verify(events).emit(1L, 91L, "dispatch.request", now);
        verify(nearby, never()).search(anyLong(), anyDouble(), anyDouble(), anyDouble(), anyInt(), anySet(), any());
    }
}
