package com.dosth.backend.dynamic;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.dosth.backend.common.exception.ApiException;
import com.dosth.backend.config.HelperMobileProperties;
import com.dosth.backend.config.HelperWorkflowProperties;
import com.dosth.backend.config.ScheduledFulfilmentProperties;
import com.dosth.backend.dto.HelperMobileDtos.Location;
import com.dosth.backend.service.HelperEligibilityService;
import com.dosth.backend.service.HelperMobilePresenceStore;
import com.dosth.backend.service.ScheduledAvailabilityProtection;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.test.util.ReflectionTestUtils;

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

    @Test void instantDirectEligibilityEnforcesConfiguredPreServiceProtectionBuffer() {
        Instant proposedStart = Instant.parse("2026-12-21T08:00:00Z");
        Instant committedTenAm = Instant.parse("2026-12-21T10:00:00Z");
        var location = new Location(20, 85, 25, proposedStart.minusSeconds(10),
                proposedStart.minusSeconds(10), proposedStart.plusSeconds(50));
        when(presence.read(7L, proposedStart))
                .thenReturn(new HelperMobilePresenceStore.Presence(true, proposedStart.plusSeconds(60), location));
        jdbc.futureScheduledStart = committedTenAm;

        ReflectionTestUtils.setField(eligibility, "scheduledProtection",
                new ScheduledAvailabilityProtection(jdbc, workflow, scheduledPolicyWithBuffer(Duration.ofMinutes(30))));

        // Ends 09:00 before 10:00 committed job -> eligible
        eligibility.requireEligible(7, 3, 11, 19, new BigDecimal("20.001"), new BigDecimal("85.001"),
                BigDecimal.ONE, proposedStart);
        // Ends 09:30 before 10:00 committed job with PT30M buffer -> eligible
        eligibility.requireEligible(7, 3, 11, 19, new BigDecimal("20.001"), new BigDecimal("85.001"),
                new BigDecimal("1.5"), proposedStart);
        // Ends 09:45 before 10:00 committed job with PT30M buffer -> rejected
        assertThatThrownBy(() -> eligibility.requireEligible(7, 3, 11, 19,
                new BigDecimal("20.001"), new BigDecimal("85.001"), new BigDecimal("1.75"), proposedStart))
                .isInstanceOfSatisfying(ApiException.class, error -> assertThat(error.getCode()).isEqualTo("HELPER_UNAVAILABLE"));

        // Ends 09:30 becomes ineligible when configured pre-service buffer is raised to PT45M
        ReflectionTestUtils.setField(eligibility, "scheduledProtection",
                new ScheduledAvailabilityProtection(jdbc, workflow, scheduledPolicyWithBuffer(Duration.ofMinutes(45))));
        assertThatThrownBy(() -> eligibility.requireEligible(7, 3, 11, 19,
                new BigDecimal("20.001"), new BigDecimal("85.001"), new BigDecimal("1.5"), proposedStart))
                .isInstanceOfSatisfying(ApiException.class, error -> assertThat(error.getCode()).isEqualTo("HELPER_UNAVAILABLE"));
    }

    private static ScheduledFulfilmentProperties scheduledPolicyWithBuffer(Duration preServiceBuffer) {
        var defaults = ScheduledFulfilmentProperties.defaults();
        return new ScheduledFulfilmentProperties(true, true,
                defaults.minimumAdvanceTime(), defaults.schedulingHorizon(), defaults.readinessLeadTime(),
                defaults.reminderLeadTime(), defaults.reconfirmationDeadlineLeadTime(),
                defaults.offerExpiration(), defaults.discoveryRetryInterval(),
                defaults.replacementDiscoveryInterval(), defaults.capacityHoldTtl(),
                defaults.capacitySafetyBuffer(), defaults.availabilityWeight(),
                defaults.ratingWeight(), defaults.acceptanceWeight(), preServiceBuffer);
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
        Instant futureScheduledStart;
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

        @Override public <T> List<T> query(String sql, RowMapper<T> rowMapper, Object... args) {
            if (!sql.contains("x.booking_type='SCHEDULED'")) {
                throw new AssertionError("Unexpected SQL query in direct eligibility unit test");
            }
            if (futureScheduledStart == null) {
                return List.of();
            }
            Instant windowStart = ((OffsetDateTime) args[args.length - 2]).toInstant();
            Instant protectedUntil = ((OffsetDateTime) args[args.length - 1]).toInstant();
            boolean conflict = futureScheduledStart.isAfter(windowStart) && futureScheduledStart.isBefore(protectedUntil);
            if (conflict) {
                return List.of();
            }
            @SuppressWarnings("unchecked")
            T id = (T) args[0];
            return List.of(id);
        }
    }
}
