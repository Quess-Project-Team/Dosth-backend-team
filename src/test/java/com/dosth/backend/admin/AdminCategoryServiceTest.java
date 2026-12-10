package com.dosth.backend.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.dosth.backend.common.exception.ApiException;
import com.dosth.backend.dto.AdminPublishRateRequest;
import com.dosth.backend.dto.AdminPublishRateResponse;
import com.dosth.backend.dto.CategoryRateHistoryDto;
import com.dosth.backend.service.AdminAuditLogService;
import com.dosth.backend.service.AdminCategoryService;
import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

@ExtendWith(MockitoExtension.class)
class AdminCategoryServiceTest {

    @Mock
    private JdbcTemplate jdbcTemplate;

    @Mock
    private AdminAuditLogService auditLogService;

    private AdminCategoryService service;

    @BeforeEach
    void setUp() {
        service = new AdminCategoryService(jdbcTemplate, auditLogService);
    }

    private void stubCategoryAndExistingRates(long categoryId, boolean active, CategoryRateHistoryDto previousRate) {
        when(jdbcTemplate.queryForList(contains("FROM categories WHERE id = ? FOR UPDATE"), eq(categoryId)))
                .thenReturn(List.of(Map.of("id", categoryId, "name", "TestCategory", "active", active)));
        when(jdbcTemplate.query(
                contains("FROM category_rates WHERE category_id = ? ORDER BY effective_from DESC FOR UPDATE"),
                any(RowMapper.class),
                eq(categoryId)
        )).thenReturn(previousRate == null ? List.of() : List.of(previousRate));
        when(jdbcTemplate.queryForObject(
                contains("INSERT INTO category_rates"),
                eq(Long.class),
                eq(categoryId),
                any(BigDecimal.class),
                any(BigDecimal.class),
                any(BigDecimal.class),
                any(OffsetDateTime.class)
        )).thenReturn(900L);
    }

    @Test
    void publishRateUpdatesBaseRateOnInactiveCategoryWithoutChangingActiveStatus() {
        OffsetDateTime prevFrom = OffsetDateTime.now(ZoneOffset.UTC).minusDays(10);
        CategoryRateHistoryDto previous = new CategoryRateHistoryDto(
                100L, 42L, new BigDecimal("250.00"), new BigDecimal("1.00"), new BigDecimal("10.00"),
                prevFrom, null, "CURRENT", prevFrom
        );
        stubCategoryAndExistingRates(42L, false, previous);

        AdminPublishRateResponse response = service.publishRate(
                1L,
                42L,
                new AdminPublishRateRequest(new BigDecimal("350.00"), new BigDecimal("1.0"), new BigDecimal("10.00"), null)
        );

        assertThat(response.publishedRate().hourlyRate()).isEqualByComparingTo("350.00");
        assertThat(response.publishedRate().minimumHours()).isEqualByComparingTo("1.00");
        assertThat(response.publishedRate().commissionPercent()).isEqualByComparingTo("10.00");
        verify(jdbcTemplate, never()).update(contains("UPDATE categories"), any(Object[].class));
        verify(auditLogService).logAction(eq(1L), eq("CATEGORY_RATE_PUBLISHED"), eq("categories"), eq(42L), any());
    }

    @Test
    void publishRateUpdatesCommissionAndMinimumHoursOnInactiveCategory() {
        stubCategoryAndExistingRates(43L, false, null);

        AdminPublishRateResponse commissionUpdate = service.publishRate(
                1L,
                43L,
                new AdminPublishRateRequest(new BigDecimal("300.00"), new BigDecimal("1.0"), new BigDecimal("22.50"), null)
        );
        assertThat(commissionUpdate.publishedRate().commissionPercent()).isEqualByComparingTo("22.50");

        AdminPublishRateResponse minHoursUpdate = service.publishRate(
                1L,
                43L,
                new AdminPublishRateRequest(new BigDecimal("300.00"), new BigDecimal("2.5"), new BigDecimal("22.50"), null)
        );
        assertThat(minHoursUpdate.publishedRate().minimumHours()).isEqualByComparingTo("2.50");
        verify(jdbcTemplate, never()).update(contains("UPDATE categories"), any(Object[].class));
    }

    @Test
    void publishRateWorksOnActiveCategory() {
        stubCategoryAndExistingRates(44L, true, null);

        AdminPublishRateResponse response = service.publishRate(
                1L,
                44L,
                new AdminPublishRateRequest(new BigDecimal("400.00"), new BigDecimal("1.5"), new BigDecimal("15.00"), null)
        );

        assertThat(response.publishedRate().hourlyRate()).isEqualByComparingTo("400.00");
        assertThat(response.publishedRate().minimumHours()).isEqualByComparingTo("1.50");
        assertThat(response.publishedRate().commissionPercent()).isEqualByComparingTo("15.00");
    }

    @Test
    void publishRateRejectsNonHalfHourMinimumHoursOnInactiveCategory() {
        when(jdbcTemplate.queryForList(contains("FROM categories WHERE id = ? FOR UPDATE"), eq(45L)))
                .thenReturn(List.of(Map.of("id", 45L, "name", "InactiveCat", "active", false)));

        assertThatThrownBy(() -> service.publishRate(
                1L,
                45L,
                new AdminPublishRateRequest(new BigDecimal("300.00"), new BigDecimal("1.3"), new BigDecimal("15.00"), null)
        ))
                .isInstanceOf(ApiException.class)
                .satisfies(ex -> {
                    ApiException apiEx = (ApiException) ex;
                    assertThat(apiEx.getStatus()).isEqualTo(HttpStatus.BAD_REQUEST);
                    assertThat(apiEx.getCode()).isEqualTo("VALIDATION_ERROR");
                });
    }

    @Test
    void publishRateReturnsNotFoundWhenCategoryMissing() {
        when(jdbcTemplate.queryForList(contains("FROM categories WHERE id = ? FOR UPDATE"), eq(999L)))
                .thenReturn(List.of());

        assertThatThrownBy(() -> service.publishRate(
                1L,
                999L,
                new AdminPublishRateRequest(new BigDecimal("300.00"), new BigDecimal("1.0"), new BigDecimal("10.00"), null)
        ))
                .isInstanceOf(ApiException.class)
                .satisfies(ex -> {
                    ApiException apiEx = (ApiException) ex;
                    assertThat(apiEx.getStatus()).isEqualTo(HttpStatus.NOT_FOUND);
                    assertThat(apiEx.getCode()).isEqualTo("CATEGORY_NOT_FOUND");
                });
    }
}
