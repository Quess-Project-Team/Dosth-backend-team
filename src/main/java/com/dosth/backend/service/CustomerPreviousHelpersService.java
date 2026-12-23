package com.dosth.backend.service;

import com.dosth.backend.common.exception.ApiException;
import com.dosth.backend.dto.CustomerMobileDtos.CustomerPageResponse;
import com.dosth.backend.dto.CustomerPreviousHelperDtos.LastCompletedService;
import com.dosth.backend.dto.CustomerPreviousHelperDtos.EligibleCategory;
import com.dosth.backend.dto.CustomerPreviousHelperDtos.EligibleTask;
import com.dosth.backend.dto.CustomerPreviousHelperDtos.PreviousHelperResponse;
import com.dosth.backend.dto.ProfilePictureUrls;
import com.dosth.backend.dynamic.DirectBookingFallbackPricing;
import java.sql.Array;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class CustomerPreviousHelpersService {
    private static final String HISTORY_SQL = """
            WITH successful_bookings AS (
                SELECT b.id AS booking_id, b.helper_id, b.category_id, c.name AS category_name,
                       js.ended_at,
                       array_remove(array_agg(t.id ORDER BY t.id), NULL) AS task_ids,
                       array_remove(array_agg(t.name ORDER BY t.id), NULL) AS task_names
                FROM bookings b
                JOIN job_sessions js ON js.booking_id = b.id AND js.ended_at IS NOT NULL
                JOIN categories c ON c.id = b.category_id
                LEFT JOIN booking_items bi ON bi.booking_id = b.id
                LEFT JOIN tasks t ON t.id = bi.task_id AND t.category_id = b.category_id
                WHERE b.customer_id = ?
                  AND b.helper_id IS NOT NULL
                  AND b.status::text IN ('COMPLETED', 'PAID')
                GROUP BY b.id, b.helper_id, b.category_id, c.name, js.ended_at
            ), ranked AS (
                SELECT s.*,
                       count(*) OVER (PARTITION BY s.helper_id) AS completed_booking_count,
                       row_number() OVER (
                           PARTITION BY s.helper_id ORDER BY s.ended_at DESC, s.booking_id DESC
                       ) AS helper_rank
                FROM successful_bookings s
            )
            SELECT r.helper_id, hp.full_name, hp.photo_object_key, hp.photo_media_type,
                   hp.photo_size_bytes, hp.photo_sha256, hp.approval_status,
                   u.status::text AS account_status, hp.rating_average, hp.rating_count,
                   r.category_id, r.category_name, r.task_ids, r.task_names,
                   r.ended_at AS last_booking_at, r.completed_booking_count
            FROM ranked r
            JOIN helper_profiles hp ON hp.user_id = r.helper_id
            JOIN users u ON u.id = hp.user_id
            WHERE r.helper_rank = 1
            """;
    private static final String COUNT_SQL = """
            SELECT count(DISTINCT b.helper_id)
            FROM bookings b
            JOIN job_sessions js ON js.booking_id=b.id AND js.ended_at IS NOT NULL
            JOIN helper_profiles hp ON hp.user_id=b.helper_id
            JOIN users u ON u.id=hp.user_id
            WHERE b.customer_id=? AND b.helper_id IS NOT NULL AND b.status::text IN ('COMPLETED','PAID')
            """;

    private final JdbcTemplate jdbc;
    private final HelperMobilePresenceStore presence;
    private final HelperEligibilityService eligibility;
    private final DirectBookingFallbackPricing fallbackPricing;
    private final Clock clock;

    public CustomerPreviousHelpersService(JdbcTemplate jdbc, HelperMobilePresenceStore presence,
            HelperEligibilityService eligibility, @Qualifier("helperMobileClock") Clock clock) {
        this(jdbc, presence, eligibility, null, clock);
    }

    @org.springframework.beans.factory.annotation.Autowired
    public CustomerPreviousHelpersService(JdbcTemplate jdbc, HelperMobilePresenceStore presence,
            HelperEligibilityService eligibility, DirectBookingFallbackPricing fallbackPricing,
            @Qualifier("helperMobileClock") Clock clock) {
        this.jdbc = jdbc; this.presence = presence; this.eligibility = eligibility;
        this.fallbackPricing = fallbackPricing; this.clock = clock;
    }

    @Transactional(readOnly = true)
    public CustomerPageResponse<PreviousHelperResponse> list(long customerId, String filter, int page, int size) {
        if (page < 0) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_PAGE", "Page must not be negative");
        }
        if (size < 1 || size > 100) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_SIZE", "Size must be between 1 and 100");
        }
        String normalizedFilter = filter == null || filter.isBlank() ? "RECENT" : filter.trim().toUpperCase(java.util.Locale.ROOT);
        if (!List.of("RECENT", "TOP_RATED", "AVAILABLE_NOW").contains(normalizedFilter)) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_FILTER", "Filter must be RECENT, TOP_RATED or AVAILABLE_NOW");
        }
        if (!Boolean.TRUE.equals(jdbc.queryForObject(
                "SELECT EXISTS(SELECT 1 FROM users WHERE id = ? AND role = 'CUSTOMER' AND status = 'ACTIVE')",
                Boolean.class, customerId))) {
            throw new ApiException(HttpStatus.FORBIDDEN, "ACTIVE_CUSTOMER_REQUIRED", "An active customer account is required");
        }

        long total = 0;
        List<PreviousHelperResponse> history;
        if (normalizedFilter.equals("AVAILABLE_NOW")) {
            history = jdbc.query(HISTORY_SQL, (rs, rowNum) -> map(rs), customerId);
        } else {
            Long count = jdbc.queryForObject(COUNT_SQL, Long.class, customerId);
            total = count == null ? 0 : count;
            String order = normalizedFilter.equals("TOP_RATED")
                    ? " ORDER BY hp.rating_average DESC NULLS LAST,hp.rating_count DESC,r.ended_at DESC,r.helper_id ASC"
                    : " ORDER BY r.ended_at DESC,r.helper_id ASC";
            history = jdbc.query(HISTORY_SQL + order + " LIMIT ? OFFSET ?", (rs, rowNum) -> map(rs),
                    customerId, size, (long) page * size);
        }
        Instant now = clock.instant();
        Map<Long, HelperMobilePresenceStore.Presence> live = presence.readAll(
                history.stream().map(PreviousHelperResponse::id).toList(), now);
        Map<Long, List<EligibleCategory>> eligibleCategories = eligibleCategories(history.stream()
                .map(PreviousHelperResponse::id).toList(), now);
        List<PreviousHelperResponse> helpers = new ArrayList<>(history.size());
        for (PreviousHelperResponse helper : history) {
            HelperMobilePresenceStore.Presence state = live.getOrDefault(helper.id(),
                    new HelperMobilePresenceStore.Presence(false, null, null));
            boolean fresh = state.online() && state.location() != null
                    && !state.location().capturedAt().isAfter(now)
                    && state.location().freshUntil().isAfter(now);
            HelperEligibilityService.Eligibility helperEligibility = eligibility.check(helper.id());
            List<EligibleCategory> categories = eligibleCategories.getOrDefault(helper.id(), List.of());
            List<String> reasons = new ArrayList<>(helperEligibility.reasons());
            if (!state.online()) reasons.add("OFFLINE");
            if (state.online() && !fresh) reasons.add("LOCATION_STALE");
            if (categories.isEmpty()) reasons.add("NO_ELIGIBLE_TASKS");
            boolean canBook = helperEligibility.eligible() && fresh && !categories.isEmpty();
            helpers.add(new PreviousHelperResponse(helper.id(), helper.fullName(), helper.profilePictureUrl(),
                    helper.profilePictureVersion(), helper.ratingAverage(), helper.ratingCount(), state.online(),
                    fresh, canBook, List.copyOf(reasons), categories, helper.lastBookingAt(),
                    helper.lastCompletedService(), helper.completedBookingCount()));
        }
        List<PreviousHelperResponse> content;
        if (normalizedFilter.equals("AVAILABLE_NOW")) {
            helpers.removeIf(helper -> !helper.bookingEligible());
            helpers.sort(Comparator.comparing(PreviousHelperResponse::lastBookingAt,
                    Comparator.nullsLast(Comparator.reverseOrder())).thenComparing(PreviousHelperResponse::id));
            total = helpers.size();
            long offset = (long) page * size;
            int from = (int) Math.min(total, offset);
            int to = (int) Math.min(total, offset + size);
            content = List.copyOf(helpers.subList(from, to));
        } else {
            content = List.copyOf(helpers);
        }
        int totalPages = (int) Math.ceil((double) total / size);
        return new CustomerPageResponse<>(content, page, size, total, totalPages,
                page == 0, page >= totalPages - 1);
    }

    private Map<Long, List<EligibleCategory>> eligibleCategories(List<Long> helperIds, Instant now) {
        List<Long> ids = helperIds.stream().filter(Objects::nonNull).distinct().toList();
        if (ids.isEmpty()) return Map.of();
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
        List<Object> args = new ArrayList<>(); args.add(now.toString()); args.add(now.toString()); args.addAll(ids);
        record TaskRow(long helperId,long categoryId,String categoryName,long taskId,String taskName,Long configurationId,Integer schemaVersion,Boolean supportsInstant){}
        List<TaskRow> rows = jdbc.query(sql, (rs,n) -> {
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
        Map<Long,Map<Long,List<EligibleTask>>> grouped = new LinkedHashMap<>();
        Map<Long,Map<Long,String>> names = new HashMap<>();
        Map<String,Boolean> fallbackCache = new HashMap<>();
        for (TaskRow row : rows) {
            Long cfgId = row.configurationId();
            int schemaVer;
            if (row.supportsInstant() != null) {
                if (!Boolean.TRUE.equals(row.supportsInstant())) continue;
                schemaVer = row.schemaVersion() == null ? DirectBookingFallbackPricing.FALLBACK_SCHEMA_VERSION : row.schemaVersion();
            } else {
                String cacheKey = row.categoryId() + ":" + row.taskId();
                boolean allowed = fallbackCache.computeIfAbsent(cacheKey,
                        ignored -> fallbackPricing != null && fallbackPricing.supportsInstantFallback(row.categoryId(), row.taskId(), now));
                if (!allowed) continue;
                cfgId = null;
                schemaVer = DirectBookingFallbackPricing.FALLBACK_SCHEMA_VERSION;
            }
            grouped.computeIfAbsent(row.helperId(), ignored -> new LinkedHashMap<>())
                    .computeIfAbsent(row.categoryId(), ignored -> new ArrayList<>())
                    .add(new EligibleTask(row.taskId(),row.taskName(),cfgId,schemaVer));
            names.computeIfAbsent(row.helperId(), ignored -> new HashMap<>()).put(row.categoryId(), row.categoryName());
        }
        Map<Long,List<EligibleCategory>> result = new LinkedHashMap<>();
        grouped.forEach((helper,categories) -> {
            List<EligibleCategory> values = new ArrayList<>();
            categories.forEach((category,tasks) -> values.add(new EligibleCategory(category,names.get(helper).get(category),List.copyOf(tasks))));
            result.put(helper,List.copyOf(values));
        });
        return result;
    }

    private PreviousHelperResponse map(ResultSet rs) throws SQLException {
        long id = rs.getLong("helper_id");
        long photoSize = rs.getLong("photo_size_bytes");
        boolean completePicture = !rs.wasNull() && photoSize > 0
                && rs.getString("photo_object_key") != null
                && rs.getString("photo_media_type") != null;
        boolean publiclyVisible = "ACTIVE".equals(rs.getString("account_status"))
                && "APPROVED".equals(rs.getString("approval_status"));
        String version = completePicture && publiclyVisible ? ProfilePictureUrls.versionToken(rs.getString("photo_sha256")) : null;
        String pictureUrl = publiclyVisible && version != null
                ? ProfilePictureUrls.publicHelperPicture(id, rs.getString("photo_sha256")) : null;
        return new PreviousHelperResponse(
                id,
                rs.getString("full_name"),
                pictureUrl,
                version,
                rs.getBigDecimal("rating_average"),
                rs.getInt("rating_count"),
                false,
                false,
                false,
                List.of("PRESENCE_NOT_LOADED"),
                List.of(),
                rs.getObject("last_booking_at", OffsetDateTime.class),
                new LastCompletedService(rs.getLong("category_id"), rs.getString("category_name"),
                        longs(rs.getArray("task_ids")), strings(rs.getArray("task_names"))),
                rs.getLong("completed_booking_count"));
    }

    private static List<Long> longs(Array value) throws SQLException {
        if (value == null) return List.of();
        Object raw = value.getArray();
        List<Long> result = new ArrayList<>();
        for (Object item : (Object[]) raw) if (item instanceof Number number) result.add(number.longValue());
        return List.copyOf(result);
    }

    private static List<String> strings(Array value) throws SQLException {
        if (value == null) return List.of();
        Object raw = value.getArray();
        List<String> result = new ArrayList<>();
        for (Object item : (Object[]) raw) if (item != null) result.add(item.toString());
        return List.copyOf(result);
    }
}
