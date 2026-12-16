package com.dosth.backend.service;

import com.dosth.backend.common.exception.ApiException;
import com.dosth.backend.dto.AdminCategoryPageResponse;
import com.dosth.backend.dto.AdminCategoryResponse;
import com.dosth.backend.dto.AdminCreateCategoryRequest;
import com.dosth.backend.dto.AdminPublishRateRequest;
import com.dosth.backend.dto.AdminPublishRateResponse;
import com.dosth.backend.dto.AdminUpdateCategoryRequest;
import com.dosth.backend.dto.CategoryImpactDto;
import com.dosth.backend.dto.CategoryRateHistoryDto;
import com.dosth.backend.dto.CategoryRateSummaryDto;
import com.dosth.backend.validation.CategoryNameValidator;
import com.dosth.backend.catalog.CatalogMediaUrls;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class AdminCategoryService {

    private static final List<String> BLOCKING_REFERENCING_TABLES = List.of(
            "bookings",
            "tasks",
            "helper_categories"
    );
    private static final String CATEGORY_IN_USE_MESSAGE =
            "Category is in use and cannot be deleted. Deactivate it instead.";

    private final JdbcTemplate jdbcTemplate;
    private final AdminAuditLogService auditLogService;

    public AdminCategoryService(JdbcTemplate jdbcTemplate, AdminAuditLogService auditLogService) {
        this.jdbcTemplate = jdbcTemplate;
        this.auditLogService = auditLogService;
    }

    @Transactional(readOnly = true)
    public AdminCategoryPageResponse listCategories(
            int page,
            int size,
            String activeFilter,
            String query,
            String sortBy,
            String direction
    ) {
        int safePage = Math.max(0, page);
        int safeSize = Math.min(100, Math.max(1, size));
        int offset = safePage * safeSize;

        StringBuilder whereClause = new StringBuilder(" WHERE 1=1 ");
        List<Object> params = new ArrayList<>();

        if (activeFilter != null) {
            String normalizedActive = activeFilter.trim().toLowerCase(Locale.ROOT);
            if ("true".equals(normalizedActive)) {
                whereClause.append(" AND c.active = ? ");
                params.add(true);
            } else if ("false".equals(normalizedActive)) {
                whereClause.append(" AND c.active = ? ");
                params.add(false);
            } else if (!"all".equals(normalizedActive)) {
                throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_PARAMETER",
                        "Invalid active filter: must be 'all', 'true', or 'false'");
            }
        }

        if (query != null && !query.trim().isEmpty()) {
            String sanitized = escapeLike(query.trim());
            whereClause.append(" AND c.name ILIKE ? ESCAPE '\\' ");
            params.add("%" + sanitized + "%");
        }

        String sortColumn = switch (sortBy != null ? sortBy.toLowerCase() : "displayorder") {
            case "displayorder", "display_order" -> "c.display_order";
            case "createdat", "created_at" -> "c.created_at";
            case "id" -> "c.id";
            default -> "c.name";
        };

        String sortDir = "DESC".equalsIgnoreCase(direction) ? "DESC" : "ASC";

        String countSql = "SELECT count(*) FROM categories c " + whereClause;
        Long totalElements = jdbcTemplate.queryForObject(countSql, Long.class, params.toArray());
        long total = totalElements != null ? totalElements : 0L;

        String listSql = """
            SELECT c.id, c.name, c.description, c.active, c.created_at, c.updated_at, c.image_sha256, c.display_order,
                   cr.id as rate_id, cr.hourly_rate, cr.minimum_hours, cr.commission_percent, cr.effective_from,
                   COALESCE(hc_agg.helper_count, 0) as helper_count,
                   COALESCE(b_agg.booking_count, 0) as booking_count
            FROM categories c
            LEFT JOIN (
                SELECT DISTINCT ON (category_id)
                       id, category_id, hourly_rate, minimum_hours, commission_percent, effective_from
                FROM category_rates
                WHERE effective_from <= NOW() AND (effective_to IS NULL OR effective_to > NOW())
                ORDER BY category_id, effective_from DESC
            ) cr ON cr.category_id = c.id
            LEFT JOIN (
                SELECT category_id, count(*) as helper_count
                FROM helper_categories
                GROUP BY category_id
            ) hc_agg ON hc_agg.category_id = c.id
            LEFT JOIN (
                SELECT category_id, count(*) as booking_count
                FROM bookings
                GROUP BY category_id
            ) b_agg ON b_agg.category_id = c.id
            """
            + whereClause
            + " ORDER BY " + sortColumn + " " + sortDir + ", c.id " + sortDir
            + " LIMIT ? OFFSET ?";

        List<Object> queryParams = new ArrayList<>(params);
        queryParams.add(safeSize);
        queryParams.add(offset);

        List<AdminCategoryResponse> content = jdbcTemplate.query(listSql, (rs, rowNum) -> {
            Long rateId = rs.getObject("rate_id", Long.class);
            CategoryRateSummaryDto currentRate = null;
            if (rateId != null) {
                currentRate = new CategoryRateSummaryDto(
                        rateId,
                        rs.getBigDecimal("hourly_rate"),
                        rs.getBigDecimal("minimum_hours"),
                        rs.getBigDecimal("commission_percent"),
                        rs.getObject("effective_from", OffsetDateTime.class)
                );
            }

            return new AdminCategoryResponse(
                    rs.getLong("id"),
                    rs.getString("name"),
                    rs.getString("description"),
                    rs.getBoolean("active"),
                    currentRate != null,
                    rs.getObject("created_at", OffsetDateTime.class),
                    rs.getObject("updated_at", OffsetDateTime.class),
                    currentRate,
                    rs.getLong("helper_count"),
                    rs.getLong("booking_count"),
                    null,
                    CatalogMediaUrls.category(rs.getLong("id"), rs.getString("image_sha256")),
                    rs.getInt("display_order")
            );
        }, queryParams.toArray());

        int totalPages = safeSize > 0 ? (int) Math.ceil((double) total / safeSize) : 0;
        boolean first = safePage == 0;
        boolean last = safePage >= totalPages - 1 || totalPages == 0;

        return new AdminCategoryPageResponse(content, safePage, safeSize, total, totalPages, first, last);
    }

    @Transactional
    public AdminCategoryResponse createCategory(Long adminUserId, AdminCreateCategoryRequest request) {
        String trimmedName = CategoryNameValidator.normalize(request.name());

        Integer existing = jdbcTemplate.queryForObject(
                "SELECT count(*) FROM categories WHERE lower(name) = lower(?)",
                Integer.class,
                trimmedName
        );
        if (existing != null && existing > 0) {
            throw new ApiException(HttpStatus.CONFLICT, "CATEGORY_NAME_TAKEN", "Category with this name already exists");
        }

        boolean active = request.active() == null || request.active();
        int displayOrder = displayOrder(request.displayOrder(), 0);
        String description = request.description() != null && !request.description().isBlank() ? request.description().trim() : null;

        Long categoryId = jdbcTemplate.queryForObject("""
            INSERT INTO categories (name, description, active, display_order, created_at, updated_at)
            VALUES (?, ?, ?, ?, NOW(), NOW())
            RETURNING id
            """, Long.class, trimmedName, description, active, displayOrder);

        auditLogService.logAction(
                adminUserId,
                "CATEGORY_CREATED",
                "categories",
                categoryId,
                Map.of("name", trimmedName, "active", active, "displayOrder", displayOrder)
        );

        return getCategoryById(categoryId, null);
    }

    @Transactional
    public AdminCategoryResponse updateCategory(Long adminUserId, Long categoryId, AdminUpdateCategoryRequest request) {
        if (!request.hasUpdates()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", "At least one field must be provided for update");
        }

        String selectSql = "SELECT id, name, description, active, created_at, updated_at, display_order FROM categories WHERE id = ? FOR UPDATE";
        List<Map<String, Object>> rows = jdbcTemplate.queryForList(selectSql, categoryId);
        if (rows.isEmpty()) {
            throw new ApiException(HttpStatus.NOT_FOUND, "CATEGORY_NOT_FOUND", "Category not found");
        }

        Map<String, Object> current = rows.get(0);
        String oldName = (String) current.get("name");
        String oldDesc = (String) current.get("description");
        boolean oldActive = (Boolean) current.get("active");
        int oldDisplayOrder = ((Number) current.getOrDefault("display_order", 0)).intValue();

        String newName = oldName;
        if (request.name() != null) {
            String trimmed = CategoryNameValidator.normalize(request.name());
            if (!trimmed.equalsIgnoreCase(oldName)) {
                Integer existing = jdbcTemplate.queryForObject(
                        "SELECT count(*) FROM categories WHERE lower(name) = lower(?) AND id <> ?",
                        Integer.class,
                        trimmed,
                        categoryId
                );
                if (existing != null && existing > 0) {
                    throw new ApiException(HttpStatus.CONFLICT, "CATEGORY_NAME_TAKEN", "Category with this name already exists");
                }
            }
            newName = trimmed;
        }

        String newDesc = request.description() != null ? request.description().trim() : oldDesc;
        boolean newActive = request.active() != null ? request.active() : oldActive;
        int newDisplayOrder = displayOrder(request.displayOrder(), oldDisplayOrder);

        jdbcTemplate.update("""
            UPDATE categories
            SET name = ?, description = ?, active = ?, display_order = ?, updated_at = NOW()
            WHERE id = ?
            """, newName, newDesc, newActive, newDisplayOrder, categoryId);

        Map<String, Object> oldMap = new HashMap<>();
        oldMap.put("name", oldName);
        oldMap.put("description", oldDesc);
        oldMap.put("active", oldActive);
        oldMap.put("displayOrder", oldDisplayOrder);

        Map<String, Object> newMap = new HashMap<>();
        newMap.put("name", newName);
        newMap.put("description", newDesc);
        newMap.put("active", newActive);
        newMap.put("displayOrder", newDisplayOrder);

        auditLogService.logAction(
                adminUserId,
                "CATEGORY_UPDATED",
                "categories",
                categoryId,
                Map.of("old", oldMap, "new", newMap)
        );

        CategoryImpactDto impact = null;
        if (oldActive && !newActive) {
            auditLogService.logAction(adminUserId, "CATEGORY_DEACTIVATED", "categories", categoryId, Map.of("reason", "Deactivated by admin"));
            impact = computeImpact(categoryId);
        } else if (!oldActive && newActive) {
            auditLogService.logAction(adminUserId, "CATEGORY_REACTIVATED", "categories", categoryId, Map.of("reason", "Reactivated by admin"));
        }

        return getCategoryById(categoryId, impact);
    }

    /**
     * Hard-deletes an unused category along with any category_rates rows; rejects categories
     * referenced by bookings, tasks, or helper_categories with 409 CATEGORY_IN_USE.
     */
    @Transactional
    public void deleteCategory(Long adminUserId, Long categoryId) {
        String categorySql = "SELECT id, name, active FROM categories WHERE id = ? FOR UPDATE";
        List<Map<String, Object>> rows = jdbcTemplate.queryForList(categorySql, categoryId);
        if (rows.isEmpty()) {
            throw new ApiException(HttpStatus.NOT_FOUND, "CATEGORY_NOT_FOUND", "Category not found");
        }

        Map<String, Object> category = rows.get(0);
        String name = (String) category.get("name");
        boolean active = Boolean.TRUE.equals(category.get("active"));

        if (hasBlockingCategoryReferences(categoryId)) {
            throw categoryInUseException();
        }

        int ratesDeleted;
        try {
            ratesDeleted = jdbcTemplate.update("DELETE FROM category_rates WHERE category_id = ?", categoryId);
            int deleted = jdbcTemplate.update("DELETE FROM categories WHERE id = ?", categoryId);
            if (deleted == 0) {
                throw new ApiException(HttpStatus.NOT_FOUND, "CATEGORY_NOT_FOUND", "Category not found");
            }
        } catch (DataIntegrityViolationException ex) {
            throw categoryInUseException();
        }

        auditLogService.logAction(
                adminUserId,
                "CATEGORY_DELETED",
                "categories",
                categoryId,
                Map.of("name", name, "active", active, "ratesDeleted", ratesDeleted)
        );
    }

    private boolean hasBlockingCategoryReferences(Long categoryId) {
        for (String table : BLOCKING_REFERENCING_TABLES) {
            Boolean exists = jdbcTemplate.queryForObject(
                    "SELECT EXISTS (SELECT 1 FROM " + table + " WHERE category_id = ?)",
                    Boolean.class,
                    categoryId
            );
            if (Boolean.TRUE.equals(exists)) {
                return true;
            }
        }
        return false;
    }

    private static ApiException categoryInUseException() {
        return new ApiException(HttpStatus.CONFLICT, "CATEGORY_IN_USE", CATEGORY_IN_USE_MESSAGE);
    }

    @Transactional(readOnly = true)
    public List<CategoryRateHistoryDto> getRateHistory(Long categoryId) {
        verifyCategoryExists(categoryId);

        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);

        String sql = """
            SELECT id, category_id, hourly_rate, minimum_hours, commission_percent,
                   effective_from, effective_to, created_at
            FROM category_rates
            WHERE category_id = ?
            ORDER BY effective_from DESC, id DESC
            """;

        return jdbcTemplate.query(sql, (rs, rowNum) -> {
            OffsetDateTime effFrom = rs.getObject("effective_from", OffsetDateTime.class);
            OffsetDateTime effTo = rs.getObject("effective_to", OffsetDateTime.class);

            String status;
            if (effFrom.isAfter(now)) {
                status = "SCHEDULED";
            } else if (effTo != null && !effTo.isAfter(now)) {
                status = "EXPIRED";
            } else {
                status = "CURRENT";
            }

            return new CategoryRateHistoryDto(
                    rs.getLong("id"),
                    rs.getLong("category_id"),
                    rs.getBigDecimal("hourly_rate"),
                    rs.getBigDecimal("minimum_hours"),
                    rs.getBigDecimal("commission_percent"),
                    effFrom,
                    effTo,
                    status,
                    rs.getObject("created_at", OffsetDateTime.class)
            );
        }, categoryId);
    }

    @Transactional
    public AdminPublishRateResponse publishRate(Long adminUserId, Long categoryId, AdminPublishRateRequest request) {
        // 1. Lock category row (active and inactive categories may both have pricing published)
        String categorySql = "SELECT id, name, active FROM categories WHERE id = ? FOR UPDATE";
        List<Map<String, Object>> categories = jdbcTemplate.queryForList(categorySql, categoryId);
        if (categories.isEmpty()) {
            throw new ApiException(HttpStatus.NOT_FOUND, "CATEGORY_NOT_FOUND", "Category not found");
        }

        // 2. Validate rate multiples
        BigDecimal minHours = request.minimumHours();
        if (minHours.multiply(BigDecimal.valueOf(2)).remainder(BigDecimal.ONE).compareTo(BigDecimal.ZERO) != 0) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", "Minimum hours must be a multiple of 0.5");
        }

        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);
        OffsetDateTime effectiveFrom = request.effectiveFrom() != null ? request.effectiveFrom() : now;

        // Clock skew guard: cannot be in past by > 1 min
        if (effectiveFrom.isBefore(now.minusMinutes(1))) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "RATE_EFFECTIVE_DATE_INVALID", "effectiveFrom cannot be in the past");
        }

        // 3. Check existing rates to ensure strictly later than latest version and any future scheduled versions
        String checkSql = "SELECT id, hourly_rate, minimum_hours, commission_percent, effective_from, effective_to, created_at FROM category_rates WHERE category_id = ? ORDER BY effective_from DESC FOR UPDATE";
        List<CategoryRateHistoryDto> existingRates = jdbcTemplate.query(checkSql, (rs, rowNum) -> new CategoryRateHistoryDto(
                rs.getLong("id"),
                categoryId,
                rs.getBigDecimal("hourly_rate"),
                rs.getBigDecimal("minimum_hours"),
                rs.getBigDecimal("commission_percent"),
                rs.getObject("effective_from", OffsetDateTime.class),
                rs.getObject("effective_to", OffsetDateTime.class),
                null,
                rs.getObject("created_at", OffsetDateTime.class)
        ), categoryId);

        for (CategoryRateHistoryDto existing : existingRates) {
            if (!effectiveFrom.isAfter(existing.effectiveFrom())) {
                throw new ApiException(
                        HttpStatus.BAD_REQUEST,
                        "RATE_EFFECTIVE_DATE_INVALID",
                        "New effectiveFrom must be strictly later than all existing rate versions (including scheduled future versions)"
                );
            }
        }

        // 4. Find currently open rate (effective_to IS NULL)
        CategoryRateHistoryDto previousRate = null;
        for (CategoryRateHistoryDto existing : existingRates) {
            if (existing.effectiveTo() == null) {
                previousRate = existing;
                break;
            }
        }

        if (previousRate != null) {
            jdbcTemplate.update(
                    "UPDATE category_rates SET effective_to = ? WHERE id = ?",
                    effectiveFrom,
                    previousRate.id()
            );
        }

        // 5. Insert new rate
        BigDecimal scaledHourly = request.hourlyRate().setScale(2, RoundingMode.HALF_UP);
        BigDecimal scaledMinHours = request.minimumHours().setScale(2, RoundingMode.HALF_UP);
        BigDecimal scaledCommission = request.commissionPercent().setScale(2, RoundingMode.HALF_UP);

        Long newRateId = jdbcTemplate.queryForObject("""
            INSERT INTO category_rates (category_id, hourly_rate, minimum_hours, commission_percent, effective_from, effective_to, created_at)
            VALUES (?, ?, ?, ?, ?, NULL, NOW())
            RETURNING id
            """, Long.class, categoryId, scaledHourly, scaledMinHours, scaledCommission, effectiveFrom);

        String newStatus = effectiveFrom.isAfter(now) ? "SCHEDULED" : "CURRENT";
        CategoryRateHistoryDto publishedRate = new CategoryRateHistoryDto(
                newRateId,
                categoryId,
                scaledHourly,
                scaledMinHours,
                scaledCommission,
                effectiveFrom,
                null,
                newStatus,
                now
        );

        CategoryRateHistoryDto updatedPreviousRate = null;
        if (previousRate != null) {
            updatedPreviousRate = new CategoryRateHistoryDto(
                    previousRate.id(),
                    categoryId,
                    previousRate.hourlyRate(),
                    previousRate.minimumHours(),
                    previousRate.commissionPercent(),
                    previousRate.effectiveFrom(),
                    effectiveFrom,
                    "EXPIRED",
                    previousRate.createdAt()
            );
        }

        // 6. Audit log
        Map<String, Object> auditMeta = new HashMap<>();
        auditMeta.put("publishedRateId", newRateId);
        auditMeta.put("hourlyRate", scaledHourly);
        auditMeta.put("minimumHours", scaledMinHours);
        auditMeta.put("commissionPercent", scaledCommission);
        auditMeta.put("effectiveFrom", effectiveFrom.toString());
        if (previousRate != null) {
            auditMeta.put("closedPreviousRateId", previousRate.id());
            auditMeta.put("previousEffectiveTo", effectiveFrom.toString());
        }

        auditLogService.logAction(
                adminUserId,
                "CATEGORY_RATE_PUBLISHED",
                "categories",
                categoryId,
                auditMeta
        );

        return new AdminPublishRateResponse(publishedRate, updatedPreviousRate);
    }

    private void verifyCategoryExists(Long categoryId) {
        Integer count = jdbcTemplate.queryForObject("SELECT count(*) FROM categories WHERE id = ?", Integer.class, categoryId);
        if (count == null || count == 0) {
            throw new ApiException(HttpStatus.NOT_FOUND, "CATEGORY_NOT_FOUND", "Category not found");
        }
    }

    private CategoryImpactDto computeImpact(Long categoryId) {
        Long helperCount = jdbcTemplate.queryForObject(
                "SELECT count(*) FROM helper_categories WHERE category_id = ?",
                Long.class,
                categoryId
        );
        Long activeBookingCount = jdbcTemplate.queryForObject(
                "SELECT count(*) FROM bookings WHERE category_id = ? AND status IN ('SEARCHING', 'ASSIGNED', 'EN_ROUTE', 'STARTED')",
                Long.class,
                categoryId
        );
        return new CategoryImpactDto(
                helperCount != null ? helperCount : 0L,
                activeBookingCount != null ? activeBookingCount : 0L
        );
    }

    private AdminCategoryResponse getCategoryById(Long categoryId, CategoryImpactDto impact) {
        String sql = """
            SELECT c.id, c.name, c.description, c.active, c.created_at, c.updated_at, c.image_sha256, c.display_order,
                   cr.id as rate_id, cr.hourly_rate, cr.minimum_hours, cr.commission_percent, cr.effective_from,
                   COALESCE(hc_agg.helper_count, 0) as helper_count,
                   COALESCE(b_agg.booking_count, 0) as booking_count
            FROM categories c
            LEFT JOIN (
                SELECT DISTINCT ON (category_id)
                       id, category_id, hourly_rate, minimum_hours, commission_percent, effective_from
                FROM category_rates
                WHERE effective_from <= NOW() AND (effective_to IS NULL OR effective_to > NOW())
                ORDER BY category_id, effective_from DESC
            ) cr ON cr.category_id = c.id
            LEFT JOIN (
                SELECT category_id, count(*) as helper_count
                FROM helper_categories
                GROUP BY category_id
            ) hc_agg ON hc_agg.category_id = c.id
            LEFT JOIN (
                SELECT category_id, count(*) as booking_count
                FROM bookings
                GROUP BY category_id
            ) b_agg ON b_agg.category_id = c.id
            WHERE c.id = ?
            """;

        return jdbcTemplate.query(sql, rs -> {
            if (!rs.next()) {
                throw new ApiException(HttpStatus.NOT_FOUND, "CATEGORY_NOT_FOUND", "Category not found");
            }
            Long rateId = rs.getObject("rate_id", Long.class);
            CategoryRateSummaryDto currentRate = null;
            if (rateId != null) {
                currentRate = new CategoryRateSummaryDto(
                        rateId,
                        rs.getBigDecimal("hourly_rate"),
                        rs.getBigDecimal("minimum_hours"),
                        rs.getBigDecimal("commission_percent"),
                        rs.getObject("effective_from", OffsetDateTime.class)
                );
            }
            return new AdminCategoryResponse(
                    rs.getLong("id"),
                    rs.getString("name"),
                    rs.getString("description"),
                    rs.getBoolean("active"),
                    currentRate != null,
                    rs.getObject("created_at", OffsetDateTime.class),
                    rs.getObject("updated_at", OffsetDateTime.class),
                    currentRate,
                    rs.getLong("helper_count"),
                    rs.getLong("booking_count"),
                    impact,
                    CatalogMediaUrls.category(rs.getLong("id"), rs.getString("image_sha256")),
                    rs.getInt("display_order")
            );
        }, categoryId);
    }

    private int displayOrder(Integer value, int fallback) {
        if (value != null && value < 0) throw new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", "displayOrder must be nonnegative");
        return value == null ? fallback : value;
    }

    private String escapeLike(String input) {
        return input.replace("\\", "\\\\")
                    .replace("%", "\\%")
                    .replace("_", "\\_");
    }
}
