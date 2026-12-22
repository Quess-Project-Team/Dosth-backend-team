package com.dosth.backend.helpermobile;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.dosth.backend.service.HelperAcceptanceRateService;
import java.math.BigDecimal;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

class HelperAcceptanceRateServiceTest {

    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final HelperAcceptanceRateService service = new HelperAcceptanceRateService(jdbc);

    @Test
    void ignoresNonPositiveAndMissingHelperProfiles() {
        assertThat(service.recalculate(0L)).isEqualByComparingTo("0.00");
        assertThat(service.recalculate(-5L)).isEqualByComparingTo("0.00");
        verifyNoInteractions(jdbc);

        when(jdbc.query(anyString(), any(RowMapper.class), eq(99L))).thenReturn(List.of());
        assertThat(service.recalculate(99L)).isEqualByComparingTo("0.00");
    }

    @Test
    void recalculateAllDeduplicatesSortsAndSkipsInvalidIds() {
        when(jdbc.query(anyString(), any(RowMapper.class), eq(10L))).thenReturn(List.of(10L));
        when(jdbc.query(anyString(), any(RowMapper.class), eq(20L))).thenReturn(List.of(20L));
        when(jdbc.queryForObject(anyString(), eq(BigDecimal.class), eq(10L)))
                .thenReturn(new BigDecimal("50.00"));
        when(jdbc.queryForObject(anyString(), eq(BigDecimal.class), eq(20L)))
                .thenReturn(new BigDecimal("33.33"));

        service.recalculateAll(null);
        service.recalculateAll(List.of());
        service.recalculateAll(Arrays.asList(20L, null, -1L, 0L, 10L, 20L));

        verify(jdbc, times(1)).queryForObject(anyString(), eq(BigDecimal.class), eq(10L));
        verify(jdbc, times(1)).queryForObject(anyString(), eq(BigDecimal.class), eq(20L));
    }
}
