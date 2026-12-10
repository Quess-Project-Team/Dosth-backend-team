package com.dosth.backend.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.dosth.backend.common.exception.ApiException;
import com.dosth.backend.service.AdminAuditLogService;
import com.dosth.backend.service.AdminCategoryService;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;

@ExtendWith(MockitoExtension.class)
class AdminCategoryDeleteServiceTest {

    @Mock
    private JdbcTemplate jdbcTemplate;

    @Mock
    private AdminAuditLogService auditLogService;

    private AdminCategoryService service;

    @BeforeEach
    void setUp() {
        service = new AdminCategoryService(jdbcTemplate, auditLogService);
    }

    @Test
    void deleteCategoryHardDeletesUnusedCategoryWithZeroRatesAndWritesAuditLog() {
        when(jdbcTemplate.queryForList(contains("FROM categories WHERE id = ? FOR UPDATE"), eq(12L)))
                .thenReturn(List.of(Map.of("id", 12L, "name", "Deep Cleaning", "active", true)));
        for (String table : List.of("bookings", "tasks", "helper_categories")) {
            when(jdbcTemplate.queryForObject(contains("FROM " + table), eq(Boolean.class), eq(12L)))
                    .thenReturn(false);
        }
        when(jdbcTemplate.update(eq("DELETE FROM category_rates WHERE category_id = ?"), eq(12L))).thenReturn(0);
        when(jdbcTemplate.update(eq("DELETE FROM categories WHERE id = ?"), eq(12L))).thenReturn(1);

        service.deleteCategory(99L, 12L);

        InOrder order = inOrder(jdbcTemplate, auditLogService);
        order.verify(jdbcTemplate).update("DELETE FROM category_rates WHERE category_id = ?", 12L);
        order.verify(jdbcTemplate).update("DELETE FROM categories WHERE id = ?", 12L);
        order.verify(auditLogService).logAction(
                eq(99L),
                eq("CATEGORY_DELETED"),
                eq("categories"),
                eq(12L),
                eq(Map.of("name", "Deep Cleaning", "active", true, "ratesDeleted", 0))
        );
    }

    @Test
    void deleteCategoryDeletesRatesFirstWhenOnlyCategoryRatesExist() {
        when(jdbcTemplate.queryForList(contains("FROM categories WHERE id = ? FOR UPDATE"), eq(18L)))
                .thenReturn(List.of(Map.of("id", 18L, "name", "Gardening", "active", false)));
        for (String table : List.of("bookings", "tasks", "helper_categories")) {
            when(jdbcTemplate.queryForObject(contains("FROM " + table), eq(Boolean.class), eq(18L)))
                    .thenReturn(false);
        }
        when(jdbcTemplate.update(eq("DELETE FROM category_rates WHERE category_id = ?"), eq(18L))).thenReturn(2);
        when(jdbcTemplate.update(eq("DELETE FROM categories WHERE id = ?"), eq(18L))).thenReturn(1);

        service.deleteCategory(99L, 18L);

        InOrder order = inOrder(jdbcTemplate, auditLogService);
        order.verify(jdbcTemplate).update("DELETE FROM category_rates WHERE category_id = ?", 18L);
        order.verify(jdbcTemplate).update("DELETE FROM categories WHERE id = ?", 18L);
        order.verify(auditLogService).logAction(
                eq(99L),
                eq("CATEGORY_DELETED"),
                eq("categories"),
                eq(18L),
                eq(Map.of("name", "Gardening", "active", false, "ratesDeleted", 2))
        );
    }

    @Test
    void deleteCategoryThrowsNotFoundWhenCategoryDoesNotExist() {
        when(jdbcTemplate.queryForList(contains("FROM categories WHERE id = ? FOR UPDATE"), eq(404L)))
                .thenReturn(List.of());

        assertThatThrownBy(() -> service.deleteCategory(99L, 404L))
                .isInstanceOf(ApiException.class)
                .satisfies(ex -> {
                    ApiException apiEx = (ApiException) ex;
                    assertThat(apiEx.getStatus()).isEqualTo(HttpStatus.NOT_FOUND);
                    assertThat(apiEx.getCode()).isEqualTo("CATEGORY_NOT_FOUND");
                });

        verify(jdbcTemplate, never()).queryForObject(anyString(), eq(Boolean.class), any());
        verify(jdbcTemplate, never()).update(contains("DELETE FROM category_rates"), any(Object[].class));
        verify(jdbcTemplate, never()).update(contains("DELETE FROM categories"), any(Object[].class));
        verify(auditLogService, never()).logAction(any(), any(), any(), any(), any());
    }

    @ParameterizedTest
    @ValueSource(strings = {"bookings", "tasks", "helper_categories"})
    void deleteCategoryRejectsBlockingReferenceWithCategoryInUse(String referencedTable) {
        when(jdbcTemplate.queryForList(contains("FROM categories WHERE id = ? FOR UPDATE"), eq(15L)))
                .thenReturn(List.of(Map.of("id", 15L, "name", "Plumbing", "active", false)));
        for (String table : List.of("bookings", "tasks", "helper_categories")) {
            if (table.equals(referencedTable)) {
                when(jdbcTemplate.queryForObject(contains("FROM " + table), eq(Boolean.class), eq(15L)))
                        .thenReturn(true);
                break;
            }
            when(jdbcTemplate.queryForObject(contains("FROM " + table), eq(Boolean.class), eq(15L)))
                    .thenReturn(false);
        }

        assertThatThrownBy(() -> service.deleteCategory(99L, 15L))
                .isInstanceOf(ApiException.class)
                .satisfies(ex -> {
                    ApiException apiEx = (ApiException) ex;
                    assertThat(apiEx.getStatus()).isEqualTo(HttpStatus.CONFLICT);
                    assertThat(apiEx.getCode()).isEqualTo("CATEGORY_IN_USE");
                    assertThat(apiEx.getMessage()).isEqualTo("Category is in use and cannot be deleted. Deactivate it instead.");
                });

        verify(jdbcTemplate, never()).update(contains("DELETE FROM category_rates"), any(Object[].class));
        verify(jdbcTemplate, never()).update(contains("DELETE FROM categories"), any(Object[].class));
        verify(auditLogService, never()).logAction(any(), any(), any(), any(), any());
    }

    @Test
    void deleteCategoryMapsDataIntegrityViolationTo409CategoryInUse() {
        when(jdbcTemplate.queryForList(contains("FROM categories WHERE id = ? FOR UPDATE"), eq(20L)))
                .thenReturn(List.of(Map.of("id", 20L, "name", "RaceCat", "active", true)));
        for (String table : List.of("bookings", "tasks", "helper_categories")) {
            when(jdbcTemplate.queryForObject(contains("FROM " + table), eq(Boolean.class), eq(20L)))
                    .thenReturn(false);
        }
        when(jdbcTemplate.update(eq("DELETE FROM category_rates WHERE category_id = ?"), eq(20L))).thenReturn(1);
        when(jdbcTemplate.update(eq("DELETE FROM categories WHERE id = ?"), eq(20L)))
                .thenThrow(new DataIntegrityViolationException("fk violation"));

        assertThatThrownBy(() -> service.deleteCategory(99L, 20L))
                .isInstanceOf(ApiException.class)
                .satisfies(ex -> {
                    ApiException apiEx = (ApiException) ex;
                    assertThat(apiEx.getStatus()).isEqualTo(HttpStatus.CONFLICT);
                    assertThat(apiEx.getCode()).isEqualTo("CATEGORY_IN_USE");
                    assertThat(apiEx.getMessage()).isEqualTo("Category is in use and cannot be deleted. Deactivate it instead.");
                });

        verify(auditLogService, never()).logAction(any(), any(), any(), any(), any());
    }
}
