package com.dosth.backend.helpermobile;

import com.dosth.backend.common.exception.ApiException;
import com.dosth.backend.config.HelperMobileProperties;
import com.dosth.backend.dto.HelperMobileDtos.LocationRequest;
import com.dosth.backend.service.HelperMobilePresenceStore;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.http.HttpStatus;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class HelperMobilePresenceStoreTest {
    private final StringRedisTemplate redis = mock(StringRedisTemplate.class);
    private final HelperMobileProperties properties = new HelperMobileProperties(Duration.ofSeconds(120),
            Duration.ofSeconds(60), Duration.ofSeconds(30), "dosth:helper-mobile:");
    private final HelperMobilePresenceStore store = new HelperMobilePresenceStore(redis, properties);
    private final Instant now = Instant.parse("2026-11-18T10:00:00Z");
    private final LocationRequest location = new LocationRequest(20.0, 85.0, 5.0, now.minusSeconds(1));

    @Test void unavailableRedisNeverBecomesOfflineOrAnEmptySuccessfulResult() {
        assertThatThrownBy(() -> store.read(1, now)).isInstanceOf(ApiException.class)
                .satisfies(e -> assertThat(((ApiException) e).getStatus()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE));
        doThrow(new IllegalStateException("provider detail must not escape")).when(redis).delete(anyString());
        assertThatThrownBy(() -> store.offline(1)).hasMessage("Helper availability is temporarily unavailable");
    }

    @Test void uncertainOnlineWriteFailsClosed() {
        when(redis.execute(any(RedisScript.class), anyList(), any(Object[].class))).thenReturn(null);
        assertThatThrownBy(() -> store.online(1, now)).isInstanceOf(ApiException.class);
    }

    @Test void atomicLocationRejectsExpiredPresence() {
        when(redis.execute(any(RedisScript.class), anyList(), any(Object[].class))).thenReturn(0L);
        assertThatThrownBy(() -> store.location(1, location, now)).isInstanceOf(ApiException.class)
                .satisfies(e -> assertThat(((ApiException) e).getCode()).isEqualTo("HELPER_OFFLINE"));
    }

    @Test void atomicLocationRejectsOutOfOrderCapture() {
        when(redis.execute(any(RedisScript.class), anyList(), any(Object[].class))).thenReturn(-1L);
        assertThatThrownBy(() -> store.location(1, location, now)).isInstanceOf(ApiException.class)
                .satisfies(e -> assertThat(((ApiException) e).getCode()).isEqualTo("STALE_LOCATION"));
    }

    @Test void locationProviderErrorsAreSanitized() {
        when(redis.execute(any(RedisScript.class), anyList(), any(Object[].class))).thenThrow(new IllegalStateException("sensitive provider detail"));
        assertThatThrownBy(() -> store.location(1, location, now)).hasMessage("Helper availability is temporarily unavailable");
    }

    @Test void onlineLeaseUsesOnlyDedicatedHelperKeysAndAnAtomicScript() {
        when(redis.execute(any(RedisScript.class), anyList(), any(Object[].class))).thenReturn(1L);
        store.online(47, now);
        verify(redis).execute(any(RedisScript.class), eq(List.of("dosth:helper-mobile:presence:47")),
                eq(Long.toString(now.plusSeconds(120).toEpochMilli())), eq("120000"));
    }
}
