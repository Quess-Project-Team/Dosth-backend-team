package com.dosth.backend.customer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.dosth.backend.dto.HelperMobileDtos.Location;
import com.dosth.backend.dynamic.DirectBookingFallbackPricing;
import com.dosth.backend.dto.ProfilePictureUrls;
import com.dosth.backend.service.CustomerPreviousHelpersService;
import com.dosth.backend.service.HelperEligibilityService;
import com.dosth.backend.service.HelperMobilePresenceStore;
import java.sql.Array;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

class CustomerPreviousHelpersServiceTest {
    private static final Instant NOW = Instant.parse("2026-12-21T09:00:00Z");

    @Test void topRatedFilterUsesServerOrderingAndPagination() {
        FixtureJdbc jdbc = new FixtureJdbc(false);
        HelperMobilePresenceStore presence = mock(HelperMobilePresenceStore.class);
        when(presence.readAll(anyCollection(), eq(NOW))).thenReturn(Map.of());
        var service = service(jdbc, presence, mock(HelperEligibilityService.class));

        var page = service.list(41, "TOP_RATED", 2, 5);

        assertThat(jdbc.historySql).contains("ORDER BY hp.rating_average DESC NULLS LAST")
                .contains("LIMIT ? OFFSET ?");
        assertThat(jdbc.historyArgs).containsExactly(41L, 5, 10L);
        assertThat(page.content()).isEmpty();
        assertThat(page.totalElements()).isEqualTo(21);
        assertThat(page.totalPages()).isEqualTo(5);
        assertThat(page.first()).isFalse();
        assertThat(page.last()).isFalse();
    }

    @Test void futureGpsBeyondSkewIsRejectedWhileWithinSkewIsFresh() throws Exception {
        FixtureJdbc jdbc = new FixtureJdbc(true);
        HelperMobilePresenceStore presence = mock(HelperMobilePresenceStore.class);
        Location beyondSkew = new Location(20, 85, 5, NOW.plusSeconds(61), NOW, NOW.plusSeconds(120));
        when(presence.readAll(anyCollection(), eq(NOW)))
                .thenReturn(Map.of(7L, new HelperMobilePresenceStore.Presence(true, NOW.plusSeconds(120), beyondSkew)));
        HelperEligibilityService eligibility = mock(HelperEligibilityService.class);
        when(eligibility.check(7L)).thenReturn(new HelperEligibilityService.Eligibility(true, List.of()));
        var service = service(jdbc, presence, eligibility);

        var available = service.list(41, "AVAILABLE_NOW", 0, 10);
        var recent = service.list(41, "RECENT", 0, 10);

        assertThat(available.content()).isEmpty();
        assertThat(available.totalElements()).isZero();
        assertThat(recent.content()).hasSize(1);
        assertThat(recent.content().getFirst().gpsFresh()).isFalse();
        assertThat(recent.content().getFirst().bookingEligible()).isFalse();
        assertThat(recent.content().getFirst().eligibilityReasons()).contains("LOCATION_STALE");

        Location withinSkew = new Location(20, 85, 5, NOW.plusSeconds(59), NOW, NOW.plusSeconds(120));
        when(presence.readAll(anyCollection(), eq(NOW)))
                .thenReturn(Map.of(7L, new HelperMobilePresenceStore.Presence(true, NOW.plusSeconds(120), withinSkew)));
        var skewedAvailable = service.list(41, "AVAILABLE_NOW", 0, 10);
        assertThat(skewedAvailable.content()).hasSize(1);
        assertThat(skewedAvailable.content().getFirst().gpsFresh()).isTrue();
        assertThat(skewedAvailable.content().getFirst().bookingEligible()).isTrue();
    }

    @Test void includesFallbackTaskWhenNoPublishedConfigurationExists() throws Exception {
        FixtureJdbc jdbc = new FixtureJdbc(true, false);
        HelperMobilePresenceStore presence = mock(HelperMobilePresenceStore.class);
        Location freshLocation = new Location(20, 85, 5, NOW.minusSeconds(5), NOW.minusSeconds(5), NOW.plusSeconds(55));
        when(presence.readAll(anyCollection(), eq(NOW)))
                .thenReturn(Map.of(7L, new HelperMobilePresenceStore.Presence(true, NOW.plusSeconds(120), freshLocation)));
        HelperEligibilityService eligibility = mock(HelperEligibilityService.class);
        when(eligibility.check(7L)).thenReturn(new HelperEligibilityService.Eligibility(true, List.of()));
        DirectBookingFallbackPricing fallback = mock(DirectBookingFallbackPricing.class);
        when(fallback.supportsInstantFallback(3L, 11L, NOW)).thenReturn(true);
        var service = new CustomerPreviousHelpersService(jdbc, presence, eligibility, fallback,
                Clock.fixed(NOW, ZoneOffset.UTC));

        var available = service.list(41, "AVAILABLE_NOW", 0, 10);

        assertThat(available.content()).hasSize(1);
        assertThat(available.content().getFirst().bookingEligible()).isTrue();
        assertThat(available.content().getFirst().eligibleCategories()).hasSize(1);
        var task = available.content().getFirst().eligibleCategories().getFirst().tasks().getFirst();
        assertThat(task.taskId()).isEqualTo(11L);
        assertThat(task.configurationId()).isNull();
        assertThat(task.schemaVersion()).isEqualTo(DirectBookingFallbackPricing.FALLBACK_SCHEMA_VERSION);
    }

    @Test void returnsApprovedProfilePictureThroughTheExistingPreviousHelpersField() throws Exception {
        FixtureJdbc jdbc = new FixtureJdbc(true, true, true);
        HelperMobilePresenceStore presence = mock(HelperMobilePresenceStore.class);
        when(presence.readAll(anyCollection(), eq(NOW))).thenReturn(Map.of());
        HelperEligibilityService eligibility = mock(HelperEligibilityService.class);
        when(eligibility.check(7L)).thenReturn(new HelperEligibilityService.Eligibility(true, List.of()));

        var page = service(jdbc, presence, eligibility).list(41, "RECENT", 0, 10);

        assertThat(page.content()).hasSize(1);
        assertThat(page.content().getFirst().profilePictureUrl())
                .isEqualTo(ProfilePictureUrls.publicHelperPicture(7L, "a".repeat(64)));
        assertThat(page.content().getFirst().profilePictureVersion()).isNotBlank();
        assertThat(page.content().getFirst().bookingEligible()).isFalse();
    }

    private static CustomerPreviousHelpersService service(FixtureJdbc jdbc,
            HelperMobilePresenceStore presence, HelperEligibilityService eligibility) {
        return new CustomerPreviousHelpersService(jdbc, presence, eligibility,
                Clock.fixed(NOW, ZoneOffset.UTC));
    }

    private static final class FixtureJdbc extends JdbcTemplate {
        private final boolean includeRows;
        private final boolean publishedTask;
        private final boolean includePhoto;
        private String historySql;
        private Object[] historyArgs;

        private FixtureJdbc(boolean includeRows) {
            this(includeRows, true, false);
        }

        private FixtureJdbc(boolean includeRows, boolean publishedTask) {
            this(includeRows, publishedTask, false);
        }

        private FixtureJdbc(boolean includeRows, boolean publishedTask, boolean includePhoto) {
            this.includeRows = includeRows;
            this.publishedTask = publishedTask;
            this.includePhoto = includePhoto;
        }

        @Override public <T> T queryForObject(String sql, Class<T> type, Object... args) {
            Object value = sql.startsWith("SELECT EXISTS") ? Boolean.TRUE : Long.valueOf(21);
            return type.cast(value);
        }

        @Override public <T> List<T> query(String sql, RowMapper<T> mapper, Object... args) {
            historySql = sql;
            historyArgs = args;
            if (!includeRows) return List.of();
            try {
                return List.of(mapper.mapRow(sql.startsWith("SELECT hc.helper_id") ? taskRow(publishedTask) : historyRow(includePhoto), 0));
            } catch (SQLException e) {
                throw new AssertionError(e);
            }
        }

        private static ResultSet historyRow(boolean includePhoto) throws SQLException {
            ResultSet row = mock(ResultSet.class);
            when(row.getLong("helper_id")).thenReturn(7L);
            when(row.getLong("photo_size_bytes")).thenReturn(includePhoto ? 512L : 0L);
            when(row.wasNull()).thenReturn(false);
            when(row.getString("photo_object_key")).thenReturn(includePhoto ? "helpers/7/profile.png" : null);
            when(row.getString("photo_media_type")).thenReturn(includePhoto ? "image/png" : null);
            when(row.getString("photo_sha256")).thenReturn(includePhoto ? "a".repeat(64) : null);
            when(row.getString("full_name")).thenReturn("Previous Helper");
            when(row.getString("account_status")).thenReturn("ACTIVE");
            when(row.getString("approval_status")).thenReturn("APPROVED");
            when(row.getBigDecimal("rating_average")).thenReturn(new java.math.BigDecimal("4.8"));
            when(row.getInt("rating_count")).thenReturn(7);
            when(row.getLong("category_id")).thenReturn(3L);
            when(row.getString("category_name")).thenReturn("Cleaning");
            Array ids = mock(Array.class);
            when(ids.getArray()).thenReturn(new Object[]{11L});
            when(row.getArray("task_ids")).thenReturn(ids);
            Array names = mock(Array.class);
            when(names.getArray()).thenReturn(new Object[]{"Deep clean"});
            when(row.getArray("task_names")).thenReturn(names);
            when(row.getObject(eq("last_booking_at"), eq(OffsetDateTime.class)))
                    .thenReturn(NOW.atOffset(ZoneOffset.UTC));
            when(row.getLong("completed_booking_count")).thenReturn(2L);
            return row;
        }

        private static ResultSet taskRow(boolean published) throws SQLException {
            ResultSet row = mock(ResultSet.class);
            when(row.getLong("helper_id")).thenReturn(7L);
            when(row.getLong("category_id")).thenReturn(3L);
            when(row.getString("category_name")).thenReturn("Cleaning");
            when(row.getLong("task_id")).thenReturn(11L);
            when(row.getString("task_name")).thenReturn("Deep clean");
            if (published) {
                when(row.getLong("configuration_id")).thenReturn(19L);
                when(row.getInt("schema_version")).thenReturn(1);
                when(row.getBoolean("supports_instant")).thenReturn(true);
                when(row.wasNull()).thenReturn(false);
            } else {
                when(row.getLong("configuration_id")).thenReturn(0L);
                when(row.getInt("schema_version")).thenReturn(0);
                when(row.getBoolean("supports_instant")).thenReturn(false);
                when(row.wasNull()).thenReturn(true);
            }
            return row;
        }
    }
}
