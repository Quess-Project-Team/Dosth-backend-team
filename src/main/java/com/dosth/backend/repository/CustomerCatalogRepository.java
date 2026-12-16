package com.dosth.backend.repository;

import com.dosth.backend.dto.CustomerMobileDtos.CategoryFormConfigResponse;
import com.dosth.backend.dto.CustomerMobileDtos.CategoryItemResponse;
import com.dosth.backend.dto.CustomerMobileDtos.TaskItemResponse;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import java.util.Optional;
import java.util.HashSet;
import java.util.Collections;
import java.util.ArrayList;
import com.dosth.backend.common.exception.ApiException;
import org.springframework.http.HttpStatus;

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
                  AND cr.effective_from <= now()
                  AND (cr.effective_to IS NULL OR cr.effective_to > now())
                ORDER BY cr.effective_from DESC
                LIMIT 1
            ) r ON true
            WHERE c.active = true
            ORDER BY c.id ASC
            """;

        // TODO(V18): select c.image_object_key, c.image_sha256, c.display_order and order by c.display_order ASC, c.id ASC
        return jdbc.query(sql, (rs, rowNum) -> mapCategoryItem(rs));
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
                  AND cr.effective_from <= now()
                  AND (cr.effective_to IS NULL OR cr.effective_to > now())
                ORDER BY cr.effective_from DESC
                LIMIT 1
            ) r ON true
            WHERE c.id = ?
            """;

        return jdbc.query(sql, (rs, rowNum) -> mapCategoryItem(rs), categoryId).stream().findFirst();
    }

    public List<TaskItemResponse> listTasksForCategory(Long categoryId) {
        String sql = """
            SELECT t.id, t.category_id, t.name, t.description, t.active
            FROM tasks t
            WHERE t.category_id = ? AND t.active = true
            ORDER BY t.id ASC
            """;

        // TODO(V18): select t.image_object_key, t.image_sha256, t.display_order and order by t.display_order ASC, t.id ASC
        return jdbc.query(sql, (rs, rowNum) -> mapTaskItem(rs), categoryId);
    }

    private CategoryItemResponse mapCategoryItem(ResultSet rs) throws SQLException {
        // TODO(V18): resolve imageUrl via Omm's CatalogMediaUrls using image_object_key + version token, and read display_order
        return new CategoryItemResponse(
                rs.getLong("id"),
                rs.getString("name"),
                rs.getString("description"),
                rs.getBoolean("active"),
                rs.getBigDecimal("starting_hourly_rate"),
                rs.getBigDecimal("minimum_hours"),
                null,
                0
        );
    }

    private TaskItemResponse mapTaskItem(ResultSet rs) throws SQLException {
        // TODO(V18): resolve imageUrl via Omm's CatalogMediaUrls using image_object_key + version token, and read display_order
        return new TaskItemResponse(
                rs.getLong("id"),
                rs.getLong("category_id"),
                rs.getString("name"),
                rs.getString("description"),
                rs.getBoolean("active"),
                null,
                0
        );
    }

    /** Lock the selected active tasks until the caller's booking transaction commits. */
    public void validateTasks(Long categoryId,List<Long> taskIds) {
        if(taskIds==null||taskIds.isEmpty())return;
        if(taskIds.size()>100||taskIds.stream().anyMatch(id->id==null||id<=0)
                ||new HashSet<>(taskIds).size()!=taskIds.size())throw invalidTasks();
        String placeholders=String.join(",",Collections.nCopies(taskIds.size(),"?"));
        List<Object> args=new ArrayList<>(taskIds);args.add(categoryId);
        var valid=jdbc.query("SELECT id FROM tasks WHERE id IN ("+placeholders+") AND category_id=? AND active FOR SHARE",
                (rs,n)->rs.getLong(1),args.toArray());
        if(valid.size()!=taskIds.size())throw invalidTasks();
    }
    private ApiException invalidTasks(){return new ApiException(HttpStatus.BAD_REQUEST,"INVALID_TASK_SELECTION",
            "Select up to 100 unique active tasks belonging to the requested service category");}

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
                  AND cr.effective_from <= now()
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
