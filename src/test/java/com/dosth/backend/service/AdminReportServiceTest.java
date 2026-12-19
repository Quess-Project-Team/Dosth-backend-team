package com.dosth.backend.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.dosth.backend.common.exception.ApiException;
import com.dosth.backend.dto.AdminReportResponse;
import java.math.BigDecimal;
import java.sql.ResultSet;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

class AdminReportServiceTest {

    private JdbcTemplate jdbcTemplate;
    private AdminReportService service;

    @BeforeEach
    void setUp() {
        jdbcTemplate = mock(JdbcTemplate.class);
        service = new AdminReportService(jdbcTemplate);
    }

    @Test
    void rejectsUnknownReportTypeAndInvalidRangesAndInvalidGroupBy() {
        assertThatThrownBy(() -> service.generateJsonReport("UNKNOWN", LocalDate.of(2026, 1, 1), LocalDate.of(2026, 1, 2), "day", 0, 20, null, null))
                .isInstanceOf(ApiException.class)
                .satisfies(ex -> {
                    ApiException api = (ApiException) ex;
                    assertThat(api.getStatus()).isEqualTo(HttpStatus.BAD_REQUEST);
                    assertThat(api.getCode()).isEqualTo("REPORT_TYPE_UNKNOWN");
                });

        assertThatThrownBy(() -> service.generateJsonReport("REVENUE_SUMMARY", LocalDate.of(2026, 2, 10), LocalDate.of(2026, 2, 1), "day", 0, 20, null, null))
                .isInstanceOf(ApiException.class)
                .satisfies(ex -> assertThat(((ApiException) ex).getCode()).isEqualTo("REPORT_RANGE_INVALID"));

        assertThatThrownBy(() -> service.generateJsonReport("REVENUE_SUMMARY", LocalDate.of(2025, 1, 1), LocalDate.of(2026, 1, 5), "day", 0, 20, null, null))
                .isInstanceOf(ApiException.class)
                .satisfies(ex -> assertThat(((ApiException) ex).getCode()).isEqualTo("REPORT_RANGE_INVALID"));

        assertThatThrownBy(() -> service.generateJsonReport("REVENUE_SUMMARY", LocalDate.of(2026, 1, 1), LocalDate.of(2026, 1, 5), "hour", 0, 20, null, null))
                .isInstanceOf(ApiException.class)
                .satisfies(ex -> assertThat(((ApiException) ex).getCode()).isEqualTo("VALIDATION_ERROR"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void helperPerformanceHandlesNullBigDecimalsSafely() throws Exception {
        ResultSet rs = mock(ResultSet.class);
        when(rs.getLong("helper_id")).thenReturn(42L);
        when(rs.getString("name")).thenReturn("Helper Null");
        when(rs.getLong("completed_jobs")).thenReturn(0L);
        when(rs.getBigDecimal("helper_earnings")).thenReturn(null);
        when(rs.getBigDecimal("rating_average")).thenReturn(null);
        when(rs.getInt("rating_count")).thenReturn(0);
        when(rs.getBigDecimal("acceptance_rate")).thenReturn(null);
        when(rs.getString("approval_status")).thenReturn("APPROVED");
        when(rs.getBigDecimal("active_job_hours")).thenReturn(null);
        when(rs.getBigDecimal("period_rating_avg")).thenReturn(null);
        when(rs.getLong("period_rating_count")).thenReturn(0L);

        when(jdbcTemplate.query(anyString(), any(RowMapper.class), any(), any(), any(), any(), any(), any(), any(), any()))
                .thenAnswer(invocation -> {
                    RowMapper<Map<String, Object>> mapper = invocation.getArgument(1);
                    return List.of(mapper.mapRow(rs, 0));
                });

        AdminReportResponse response = service.generateJsonReport(
                "HELPER_PERFORMANCE", LocalDate.of(2026, 1, 1), LocalDate.of(2026, 1, 7), "day", 0, 20, null, null
        );
        Map<String, Object> data = (Map<String, Object>) response.data();
        List<Map<String, Object>> helpers = (List<Map<String, Object>>) data.get("helpers");
        assertThat(helpers).hasSize(1);
        assertThat(helpers.get(0).get("ratingAverage")).isEqualTo(new BigDecimal("0.00"));
        assertThat(helpers.get(0).get("acceptanceRate")).isEqualTo(new BigDecimal("0.00"));
        assertThat(helpers.get(0).get("activeJobHours")).isEqualTo(new BigDecimal("0.00"));
        assertThat(helpers.get(0).get("periodRatingAverage")).isNull();
    }
}
