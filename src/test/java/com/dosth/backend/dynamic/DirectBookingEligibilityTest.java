package com.dosth.backend.dynamic;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.dosth.backend.common.exception.ApiException;
import com.dosth.backend.config.HelperMobileProperties;
import com.dosth.backend.config.HelperWorkflowProperties;
import com.dosth.backend.dto.HelperMobileDtos.Location;
import com.dosth.backend.service.HelperEligibilityService;
import com.dosth.backend.service.HelperMobilePresenceStore;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

/** Unit tests: no database, Redis, broker, filesystem or provider is contacted. */
class DirectBookingEligibilityTest {
    private final Instant now = Instant.parse("2026-12-21T09:00:00Z");
    private final FakeJdbc jdbc = new FakeJdbc();
    private final HelperEligibilityService helpers = mock(HelperEligibilityService.class);
    private final HelperMobilePresenceStore presence = mock(HelperMobilePresenceStore.class);
    private final HelperMobileProperties mobile = new HelperMobileProperties(Duration.ofSeconds(120),
            Duration.ofSeconds(60), Duration.ofSeconds(30), "dosth:helper-mobile:test:");
    private final HelperWorkflowProperties workflow = new HelperWorkflowProperties(true, true, 5000, 2, 3, 2,
            Duration.ofSeconds(60), Duration.ofMinutes(15), Duration.ZERO, Duration.ofMinutes(5), 120, 5, false);
    private DirectBookingEligibility eligibility;

    @BeforeEach void setUp() {
        eligibility = new DirectBookingEligibility(jdbc, helpers, presence, mobile, workflow);
        when(helpers.check(7L)).thenReturn(new HelperEligibilityService.Eligibility(true, List.of()));
        var location = new Location(20, 85, 25, now.minusSeconds(10), now.minusSeconds(10), now.plusSeconds(50));
        when(presence.read(7L, now)).thenReturn(new HelperMobilePresenceStore.Presence(true, now.plusSeconds(60), location));
    }

    @Test void acceptsOnlyCurrentAuthorizedTaskForOnlineFreshHelperInCoverage() {
        eligibility.requireEligible(7, 3, 11, 19, new BigDecimal("20.001"), new BigDecimal("85.001"),
                BigDecimal.ONE, now);
        assertThat(jdbc.taskChecked).isTrue();
        assertThat(jdbc.coverageChecked).isTrue();
        assertThat(jdbc.conflictChecked).isTrue();
    }

    @Test void rejectsCategoryOrTaskRemovedAfterQuote() {
        jdbc.taskEligible = false;
        assertCode("DIRECT_TASK_NOT_ELIGIBLE");
    }

    @Test void rejectsHelperWithoutApprovedKyc() {
        when(helpers.check(7L)).thenReturn(new HelperEligibilityService.Eligibility(false, List.of("KYC_NOT_APPROVED")));
        assertCode("DIRECT_HELPER_INELIGIBLE");
    }

    @Test void rejectsOfflineHelperAndStaleGps() {
        when(presence.read(7L, now)).thenReturn(new HelperMobilePresenceStore.Presence(false, null, null));
        assertCode("HELPER_OFFLINE");
        var stale = new Location(20, 85, 25, now.minusSeconds(90), now.minusSeconds(90), now.minusSeconds(30));
        when(presence.read(7L, now)).thenReturn(new HelperMobilePresenceStore.Presence(true, now.plusSeconds(60), stale));
        assertCode("HELPER_LOCATION_STALE");
    }

    @Test void acceptsFallbackDirectEligibilityWithoutConfigurationId() {
        eligibility.requireEligible(7, 3, 11, (Long) null, new BigDecimal("20.001"), new BigDecimal("85.001"),
                BigDecimal.ONE, now);
        assertThat(jdbc.taskChecked).isTrue();
        assertThat(jdbc.lastTaskSql).contains("NOT EXISTS(");
        assertThat(jdbc.coverageChecked).isTrue();
        assertThat(jdbc.conflictChecked).isTrue();
    }

    @Test void rejectsCoverageAndBookingConflictsWithoutProviderCalls() {
        jdbc.covered = false;
        assertCode("HELPER_OUT_OF_COVERAGE");
        jdbc.covered = true;
        jdbc.busy = true;
        assertCode("HELPER_UNAVAILABLE");
    }

    private void assertCode(String code) {
        assertThatThrownBy(() -> eligibility.requireEligible(7, 3, 11, 19,
                new BigDecimal("20.001"), new BigDecimal("85.001"), BigDecimal.ONE, now))
                .isInstanceOfSatisfying(ApiException.class, error -> assertThat(error.getCode()).isEqualTo(code));
    }

    private static final class FakeJdbc extends JdbcTemplate {
        boolean taskEligible = true;
        boolean covered = true;
        boolean busy;
        boolean taskChecked;
        boolean coverageChecked;
        boolean conflictChecked;
        String lastTaskSql;

        @Override public <T> T queryForObject(String sql, Class<T> type, Object... args) {
            Object value;
            if (sql.contains("FROM helper_categories hc")) { taskChecked = true; lastTaskSql = sql; value = taskEligible; }
            else if (sql.contains("ST_DWithin")) { coverageChecked = true; value = covered; }
            else if (sql.contains("FROM bookings b WHERE b.helper_id=?")) { conflictChecked = true; value = busy; }
            else throw new AssertionError("Unexpected SQL in direct eligibility unit test");
            return type.cast(value);
        }
    }
}
