package com.dosth.backend.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.dosth.backend.common.exception.ApiException;
import java.util.Map;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

/** Query-shape and pagination checks; no database or Redis connection is opened. */
class CustomerPreviousHelpersServiceTest {
    private final HistoryJdbc jdbc = new HistoryJdbc();
    private final HelperMobilePresenceStore presence = mock(HelperMobilePresenceStore.class);
    private final CustomerPreviousHelpersService service = new CustomerPreviousHelpersService(jdbc, presence,
            mock(HelperEligibilityService.class),
            Clock.fixed(Instant.parse("2026-12-21T09:00:00Z"), ZoneOffset.UTC));

    @BeforeEach
    void setUp() {
        when(presence.readAll(anyCollection(), any())).thenReturn(Map.of());
    }

    @Test
    void recentHistoryUsesDeduplicationAndServerSideLimitOffset() {
        jdbc.total = 52L;

        var page = service.list(7, " recent ", 1, 25);

        assertThat(page.content()).isEmpty();
        assertThat(page.page()).isEqualTo(1);
        assertThat(page.size()).isEqualTo(25);
        assertThat(page.totalElements()).isEqualTo(52);
        assertThat(page.totalPages()).isEqualTo(3);
        assertThat(page.first()).isFalse();
        assertThat(page.last()).isFalse();
        assertThat(jdbc.historySql).contains("PARTITION BY s.helper_id", "WHERE r.helper_rank = 1", "LIMIT ? OFFSET ?");
        assertThat(jdbc.historyArgs).containsExactly(7L, 25, 25L);
    }

    @Test
    void topRatedFilterUsesRatingOrderAndRejectsInvalidPageInputs() {
        jdbc.total = 3L;

        var page = service.list(7, "TOP_RATED", 0, 2);

        assertThat(page.totalElements()).isEqualTo(3);
        assertThat(page.totalPages()).isEqualTo(2);
        assertThat(jdbc.historySql).contains("hp.rating_average DESC NULLS LAST", "hp.rating_count DESC");
        assertThat(jdbc.historyArgs).containsExactly(7L, 2, 0L);
        assertThatThrownBy(() -> service.list(7, "unknown", 0, 2))
                .isInstanceOfSatisfying(ApiException.class,
                        error -> assertThat(error.getCode()).isEqualTo("INVALID_FILTER"));
        assertThatThrownBy(() -> service.list(7, "RECENT", -1, 2))
                .isInstanceOfSatisfying(ApiException.class,
                        error -> assertThat(error.getCode()).isEqualTo("INVALID_PAGE"));
        assertThatThrownBy(() -> service.list(7, "RECENT", 0, 101))
                .isInstanceOfSatisfying(ApiException.class,
                        error -> assertThat(error.getCode()).isEqualTo("INVALID_SIZE"));
    }

    private static final class HistoryJdbc extends JdbcTemplate {
        private long total;
        private String historySql;
        private Object[] historyArgs;

        @Override
        public <T> T queryForObject(String sql, Class<T> requiredType, Object... args) {
            Object value = sql.contains("SELECT EXISTS(SELECT 1 FROM users") ? Boolean.TRUE : total;
            return requiredType.cast(value);
        }

        @Override
        public <T> List<T> query(String sql, RowMapper<T> rowMapper, Object... args) {
            historySql = sql;
            historyArgs = args;
            return List.of();
        }
    }
}
