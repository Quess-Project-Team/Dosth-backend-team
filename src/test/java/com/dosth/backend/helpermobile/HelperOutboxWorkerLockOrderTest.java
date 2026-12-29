package com.dosth.backend.helpermobile;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.dosth.backend.service.HelperBroker;
import com.dosth.backend.service.HelperDispatchDiagnostics;
import com.dosth.backend.service.HelperDispatchService;
import com.dosth.backend.service.HelperNotificationAudience;
import com.dosth.backend.service.HelperOutboxWorker;
import com.dosth.backend.service.HelperRealtimeHandler;
import com.dosth.backend.service.HelperWorkflowMetrics;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.util.ReflectionTestUtils;

/** Proves actor-before-booking delivery lock behavior on HelperOutboxWorker.consume by event type. */
class HelperOutboxWorkerLockOrderTest {
    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final HelperDispatchService dispatch = mock(HelperDispatchService.class);
    private final HelperNotificationAudience audience = mock(HelperNotificationAudience.class);
    private final HelperOutboxWorker worker = worker();

    @SuppressWarnings("unchecked")
    private HelperOutboxWorker worker() {
        ObjectProvider<HelperRealtimeHandler> realtime = mock(ObjectProvider.class);
        HelperOutboxWorker w = new HelperOutboxWorker(
                jdbc, mock(HelperBroker.class), dispatch, audience,
                realtime, new ObjectMapper(), new HelperWorkflowMetrics(new SimpleMeterRegistry()));
        ReflectionTestUtils.setField(w, "diagnostics", mock(HelperDispatchDiagnostics.class));
        return w;
    }

    @Test
    void skipsDeliveryBookingPreLockForWorkflowCommandsWithoutRecipient() {
        when(jdbc.queryForList(contains("coalesce((payload->>'recipient_user_id')::bigint,0)"), eq(101L)))
                .thenReturn(List.of(Map.of("aggregate_id", 77L, "recipient", 0L)));
        when(jdbc.queryForList(contains("FOR UPDATE"), eq(101L)))
                .thenReturn(List.of(Map.of(
                        "aggregate_id", 77L,
                        "event_type", "dispatch.timeout",
                        "payload", "{\"assignment_generation\":0}",
                        "created_at", Timestamp.from(Instant.parse("2026-12-29T10:00:00Z")))));
        when(audience.validGeneration(0L, 77L, "dispatch.timeout", 0)).thenReturn(true);

        worker.consume(101L);

        verify(audience, never()).lockDelivery(anyLong(), anyLong());
        verify(dispatch).timeout(77L);
    }

    @Test
    void acquiresActorBeforeBookingDeliveryLockForUserTargetedNotifications() {
        when(jdbc.queryForList(contains("coalesce((payload->>'recipient_user_id')::bigint,0)"), eq(202L)))
                .thenReturn(List.of(Map.of("aggregate_id", 88L, "recipient", 55L)));
        when(jdbc.queryForList(contains("FOR UPDATE"), eq(202L)))
                .thenReturn(List.of(Map.of(
                        "aggregate_id", 88L,
                        "event_type", "booking.assigned",
                        "payload", "{\"recipient_user_id\":55,\"assignment_generation\":0}",
                        "created_at", Timestamp.from(Instant.parse("2026-12-29T10:00:00Z")))));
        when(audience.validGeneration(55L, 88L, "booking.assigned", 0)).thenReturn(true);
        when(audience.allowed(55L, 88L, "booking.assigned")).thenReturn(true);
        when(audience.obsolete(88L, "booking.assigned")).thenReturn(false);

        worker.consume(202L);

        InOrder order = inOrder(audience, jdbc);
        order.verify(audience).lockDelivery(55L, 88L);
        order.verify(jdbc).queryForList(contains("FOR UPDATE"), eq(202L));
        order.verify(jdbc).update(contains("INSERT INTO notifications"), eq(55L), eq(88L), eq("booking.assigned"), eq(202L));
        verify(dispatch, never()).dispatch(anyLong());
        verify(dispatch, never()).timeout(anyLong());
    }
}
