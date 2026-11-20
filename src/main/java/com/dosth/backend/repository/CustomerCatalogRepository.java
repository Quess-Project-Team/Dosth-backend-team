package com.dosth.backend.repository;

import com.dosth.backend.dto.CustomerMobileDtos.CategoryFormConfigResponse;
import com.dosth.backend.dto.CustomerMobileDtos.CategoryItemResponse;
import com.dosth.backend.dto.CustomerMobileDtos.TaskItemResponse;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;

@Repository
public class CustomerCatalogRepository {

    private final JdbcTemplate jdbc;

    public CustomerCatalogRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public List<CategoryItemResponse> listActiveCategories() {
        String sql = """
            SELECT c.id, c.name, c.description, c.active,
                   COALESCE(r.hourly_rate, 299.00) AS starting_hourly_rate,
                   COALESCE(r.minimum_hours, 1.00) AS minimum_hours
            FROM categories c
            LEFT JOIN LATERAL (
                SELECT hourly_rate, minimum_hours
                FROM category_rates cr
                WHERE cr.category_id = c.id
                  AND (cr.effective_to IS NULL OR cr.effective_to > now())
                ORDER BY cr.effective_from DESC
                LIMIT 1
            ) r ON true
            WHERE c.active = true
            ORDER BY c.id ASC
            """;

        return jdbc.query(sql, (rs, rowNum) -> new CategoryItemResponse(
                rs.getLong("id"),
                rs.getString("name"),
                rs.getString("description"),
                rs.getBoolean("active"),
                rs.getBigDecimal("starting_hourly_rate"),
                rs.getBigDecimal("minimum_hours")
        ));
    }

    public Optional<CategoryItemResponse> findCategoryById(Long categoryId) {
        String sql = """
            SELECT c.id, c.name, c.description, c.active,
                   COALESCE(r.hourly_rate, 299.00) AS starting_hourly_rate,
                   COALESCE(r.minimum_hours, 1.00) AS minimum_hours
            FROM categories c
            LEFT JOIN LATERAL (
                SELECT hourly_rate, minimum_hours
                FROM category_rates cr
                WHERE cr.category_id = c.id
                  AND (cr.effective_to IS NULL OR cr.effective_to > now())
                ORDER BY cr.effective_from DESC
                LIMIT 1
            ) r ON true
            WHERE c.id = ?
            """;

        return jdbc.query(sql, (rs, rowNum) -> new CategoryItemResponse(
                rs.getLong("id"),
                rs.getString("name"),
                rs.getString("description"),
                rs.getBoolean("active"),
                rs.getBigDecimal("starting_hourly_rate"),
                rs.getBigDecimal("minimum_hours")
        ), categoryId).stream().findFirst();
    }

    public List<TaskItemResponse> listTasksForCategory(Long categoryId) {
        String sql = """
            SELECT t.id, t.category_id, t.name, t.description, t.active
            FROM tasks t
            WHERE t.category_id = ? AND t.active = true
            ORDER BY t.id ASC
            """;

        return jdbc.query(sql, (rs, rowNum) -> new TaskItemResponse(
                rs.getLong("id"),
                rs.getLong("category_id"),
                rs.getString("name"),
                rs.getString("description"),
                rs.getBoolean("active")
        ), categoryId);
    }

    public Optional<CategoryFormConfigResponse> getCategoryFormConfig(Long categoryId) {
        String sql = """
            SELECT c.id, c.name,
                   COALESCE(r.hourly_rate, 299.00) AS hourly_rate,
                   COALESCE(r.minimum_hours, 1.00) AS minimum_hours,
                   COALESCE(r.commission_percent, 10.00) AS commission_percent
            FROM categories c
            LEFT JOIN LATERAL (
                SELECT hourly_rate, minimum_hours, commission_percent
                FROM category_rates cr
                WHERE cr.category_id = c.id
                  AND (cr.effective_to IS NULL OR cr.effective_to > now())
                ORDER BY cr.effective_from DESC
                LIMIT 1
            ) r ON true
            WHERE c.id = ? AND c.active = true
            """;

        return jdbc.query(sql, (rs, rowNum) -> new CategoryFormConfigResponse(
                rs.getLong("id"),
                rs.getString("name"),
                rs.getBigDecimal("hourly_rate"),
                rs.getBigDecimal("minimum_hours"),
                rs.getBigDecimal("commission_percent"),
                true, // supportsInstant
                true  // supportsScheduled
        ), categoryId).stream().findFirst();
    }
}
