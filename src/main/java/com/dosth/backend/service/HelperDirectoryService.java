package com.dosth.backend.service;

import com.dosth.backend.dto.HelperDirectoryItemResponse;
import com.dosth.backend.dto.HelperDirectoryProjection;
import com.dosth.backend.dto.HelperDirectoryResponse;
import com.dosth.backend.repository.HelperProfileRepository;
import java.sql.Timestamp;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

@Service
public class HelperDirectoryService {

    private final HelperProfileRepository helperProfileRepository;
    private final NamedParameterJdbcTemplate namedJdbcTemplate;

    public HelperDirectoryService(HelperProfileRepository helperProfileRepository) {
        this(helperProfileRepository, null);
    }

    @Autowired
    public HelperDirectoryService(HelperProfileRepository helperProfileRepository,
            NamedParameterJdbcTemplate namedJdbcTemplate) {
        this.helperProfileRepository = helperProfileRepository;
        this.namedJdbcTemplate = namedJdbcTemplate;
    }

    @Transactional(readOnly = true)
    public HelperDirectoryResponse listHelpers() {
        List<HelperDirectoryProjection> rows = helperProfileRepository.findDirectory();
        if (rows.isEmpty()) {
            return new HelperDirectoryResponse(List.of());
        }
        HelperEnrichment enrichment = loadEnrichment(rows);
        return new HelperDirectoryResponse(rows.stream()
                .map(row -> toResponse(row, enrichment))
                .toList());
    }

    @Transactional(readOnly = true)
    public HelperDirectoryItemResponse getHelper(Long id) {
        HelperDirectoryProjection row = helperProfileRepository.findDirectoryItem(id)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND,
                        "Helper not found"));
        HelperEnrichment enrichment = loadEnrichment(List.of(row));
        return toResponse(row, enrichment);
    }

    HelperDirectoryItemResponse toResponse(HelperDirectoryProjection row) {
        return toResponse(row, HelperEnrichment.EMPTY);
    }

    private HelperDirectoryItemResponse toResponse(HelperDirectoryProjection row,
            HelperEnrichment enrichment) {
        Long helperId = row.userId();
        long totalBookings = enrichment.completedBookings().getOrDefault(helperId, 0L);
        List<String> categories = enrichment.categories().getOrDefault(helperId, List.of());
        OffsetDateTime lastActive = latestUtc(row.updatedAt(), enrichment.lastLocations().get(helperId));
        return new HelperDirectoryItemResponse(
                row.userId(),
                row.fullName(),
                row.phone(),
                row.photoObjectKey(),
                row.approvalStatus(),
                row.ratingAverage(),
                row.ratingCount(),
                row.acceptanceRate(),
                utc(row.approvedAt()),
                utc(row.createdAt()),
                utc(row.updatedAt()),
                row.accountStatus(),
                totalBookings,
                categories,
                lastActive
        );
    }

    private HelperEnrichment loadEnrichment(List<HelperDirectoryProjection> rows) {
        if (namedJdbcTemplate == null || rows.isEmpty()) {
            return HelperEnrichment.EMPTY;
        }
        List<Long> helperIds = rows.stream().map(HelperDirectoryProjection::userId).toList();
        MapSqlParameterSource params = new MapSqlParameterSource("helperIds", helperIds);

        Map<Long, Long> completedBookings = new HashMap<>();
        namedJdbcTemplate.query("""
                SELECT helper_id, COUNT(*) AS completed_count
                FROM bookings
                WHERE helper_id IN (:helperIds)
                  AND status IN ('COMPLETED', 'PAID')
                GROUP BY helper_id
                """, params, rs -> {
            completedBookings.put(rs.getLong("helper_id"), rs.getLong("completed_count"));
        });

        Map<Long, List<String>> categories = new HashMap<>();
        namedJdbcTemplate.query("""
                SELECT hc.helper_id, c.name
                FROM helper_categories hc
                JOIN categories c ON c.id = hc.category_id
                WHERE hc.helper_id IN (:helperIds)
                  AND c.active = true
                ORDER BY c.display_order ASC, c.id ASC
                """, params, rs -> {
            categories.computeIfAbsent(rs.getLong("helper_id"), ignored -> new ArrayList<>())
                    .add(rs.getString("name"));
        });

        Map<Long, OffsetDateTime> lastLocations = new HashMap<>();
        namedJdbcTemplate.query("""
                SELECT helper_id, updated_at
                FROM helper_locations
                WHERE helper_id IN (:helperIds)
                """, params, rs -> {
            Timestamp ts = rs.getTimestamp("updated_at");
            if (ts != null) {
                lastLocations.put(rs.getLong("helper_id"), ts.toInstant().atOffset(ZoneOffset.UTC));
            }
        });

        return new HelperEnrichment(completedBookings, categories, lastLocations);
    }

    private OffsetDateTime latestUtc(OffsetDateTime profileUpdatedAt, OffsetDateTime locationUpdatedAt) {
        OffsetDateTime profileUtc = utc(profileUpdatedAt);
        OffsetDateTime locationUtc = utc(locationUpdatedAt);
        if (profileUtc == null) {
            return locationUtc;
        }
        if (locationUtc == null) {
            return profileUtc;
        }
        return locationUtc.isAfter(profileUtc) ? locationUtc : profileUtc;
    }

    private OffsetDateTime utc(OffsetDateTime timestamp) {
        return timestamp == null ? null : timestamp.withOffsetSameInstant(ZoneOffset.UTC);
    }

    private record HelperEnrichment(
            Map<Long, Long> completedBookings,
            Map<Long, List<String>> categories,
            Map<Long, OffsetDateTime> lastLocations
    ) {
        static final HelperEnrichment EMPTY = new HelperEnrichment(Map.of(), Map.of(), Map.of());
    }
}
