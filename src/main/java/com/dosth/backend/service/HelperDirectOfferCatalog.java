package com.dosth.backend.service;

import com.dosth.backend.dto.CustomerPreviousHelperDtos.EligibleCategory;
import com.dosth.backend.dto.CustomerPreviousHelperDtos.EligibleTask;
import com.dosth.backend.dynamic.DirectBookingFallbackPricing;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * Resolves the instant-bookable categories and tasks offered by one or more Helpers, honoring
 * published Service Configurations when present and falling back to authorized category rates when absent.
 */
@Component
public class HelperDirectOfferCatalog {
    private final JdbcTemplate jdbc;
    private final DirectBookingFallbackPricing fallbackPricing;

    @Autowired
    public HelperDirectOfferCatalog(JdbcTemplate jdbc, DirectBookingFallbackPricing fallbackPricing) {
        this.jdbc = jdbc;
        this.fallbackPricing = fallbackPricing;
    }

    public List<EligibleCategory> eligibleCategories(long helperId, Instant now) {
        return eligibleCategories(List.of(helperId), now).getOrDefault(helperId, List.of());
    }

    public Map<Long, List<EligibleCategory>> eligibleCategories(List<Long> helperIds, Instant now) {
        List<Long> ids = helperIds == null ? List.of() : helperIds.stream().filter(Objects::nonNull).distinct().toList();
        if (ids.isEmpty()) {
            return Map.of();
        }
        String marks = ids.stream().map(ignored -> "?").collect(Collectors.joining(","));
        String sql = """
                SELECT hc.helper_id,c.id AS category_id,c.name AS category_name,t.id AS task_id,t.name AS task_name,
                       sc.id AS configuration_id,r.schema_version,r.supports_instant
                FROM helper_categories hc
                JOIN categories c ON c.id=hc.category_id AND c.active
                JOIN tasks t ON t.category_id=c.id AND t.active
                LEFT JOIN service_configurations sc ON sc.task_id=t.id AND sc.active
                LEFT JOIN service_configuration_revisions r ON r.id=sc.published_revision_id
                    AND r.configuration_id=sc.id AND r.state='PUBLISHED'
                    AND (r.effective_from IS NULL OR r.effective_from<=?::timestamptz)
                    AND (r.effective_until IS NULL OR r.effective_until>?::timestamptz)
                WHERE hc.helper_id IN (""" + marks + ") ORDER BY hc.helper_id,c.id,t.id";
        List<Object> args = new ArrayList<>();
        args.add(now.toString());
        args.add(now.toString());
        args.addAll(ids);
        record TaskRow(long helperId, long categoryId, String categoryName, long taskId, String taskName,
                Long configurationId, Integer schemaVersion, Boolean supportsInstant) {}
        List<TaskRow> rows = jdbc.query(sql, (rs, n) -> {
            long rawCfg = rs.getLong("configuration_id");
            Long cfgId = rs.wasNull() ? null : rawCfg;
            int rawSchema = rs.getInt("schema_version");
            Integer schemaVer = rs.wasNull() ? null : rawSchema;
            boolean rawInstant = rs.getBoolean("supports_instant");
            Boolean instant = rs.wasNull() ? null : rawInstant;
            return new TaskRow(rs.getLong("helper_id"), rs.getLong("category_id"),
                    rs.getString("category_name"), rs.getLong("task_id"), rs.getString("task_name"),
                    cfgId, schemaVer, instant);
        }, args.toArray());
        Map<Long, Map<Long, List<EligibleTask>>> grouped = new LinkedHashMap<>();
        Map<Long, Map<Long, String>> names = new HashMap<>();
        Map<String, Boolean> fallbackCache = new HashMap<>();
        for (TaskRow row : rows) {
            Long cfgId = row.configurationId();
            int schemaVer;
            if (row.supportsInstant() != null) {
                if (!Boolean.TRUE.equals(row.supportsInstant())) {
                    continue;
                }
                schemaVer = row.schemaVersion() == null
                        ? DirectBookingFallbackPricing.FALLBACK_SCHEMA_VERSION
                        : row.schemaVersion();
            } else {
                String cacheKey = row.categoryId() + ":" + row.taskId();
                boolean allowed = fallbackCache.computeIfAbsent(cacheKey,
                        ignored -> fallbackPricing != null
                                && fallbackPricing.supportsInstantFallback(row.categoryId(), row.taskId(), now));
                if (!allowed) {
                    continue;
                }
                cfgId = null;
                schemaVer = DirectBookingFallbackPricing.FALLBACK_SCHEMA_VERSION;
            }
            grouped.computeIfAbsent(row.helperId(), ignored -> new LinkedHashMap<>())
                    .computeIfAbsent(row.categoryId(), ignored -> new ArrayList<>())
                    .add(new EligibleTask(row.taskId(), row.taskName(), cfgId, schemaVer));
            names.computeIfAbsent(row.helperId(), ignored -> new HashMap<>())
                    .put(row.categoryId(), row.categoryName());
        }
        Map<Long, List<EligibleCategory>> result = new LinkedHashMap<>();
        grouped.forEach((helper, categories) -> {
            List<EligibleCategory> values = new ArrayList<>();
            categories.forEach((category, tasks) -> values.add(
                    new EligibleCategory(category, names.get(helper).get(category), List.copyOf(tasks))));
            result.put(helper, List.copyOf(values));
        });
        return result;
    }
}
