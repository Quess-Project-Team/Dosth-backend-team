package com.dosth.backend.customer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.dosth.backend.config.HelperMobileProperties;
import com.dosth.backend.dynamic.DirectBookingEligibility;
import com.dosth.backend.dynamic.DirectBookingFallbackPricing;
import com.dosth.backend.service.CustomerEligibleHelpersService;
import com.dosth.backend.service.HelperEligibilityService;
import com.dosth.backend.service.HelperMobilePresenceStore;
import com.dosth.backend.dto.HelperMobileDtos.Location;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class CustomerEligibleHelpersServiceTest {
    private static final Instant NOW = Instant.parse("2026-12-23T10:00:00Z");

    @Mock JdbcTemplate jdbc;
    @Mock HelperEligibilityService helperEligibility;
    @Mock HelperMobilePresenceStore presence;
    @Mock DirectBookingEligibility directEligibility;
    @Mock Environment environment;
    private CustomerEligibleHelpersService service;

    @BeforeEach
    void setUp() throws Exception {
        service = new CustomerEligibleHelpersService(jdbc, helperEligibility, presence, directEligibility,
                new HelperMobileProperties(Duration.ofSeconds(120), Duration.ofSeconds(60),
                        Duration.ofSeconds(30), "dosth:helper-mobile:test:"), environment,
                Clock.fixed(NOW, ZoneOffset.UTC));
        when(environment.getProperty("dynamic.booking.quote-policy-approved", Boolean.class, false)).thenReturn(true);
        when(environment.getProperty("dynamic.booking.confirmation-policy-approved", Boolean.class, false)).thenReturn(true);
        when(jdbc.queryForObject(anyString(), eq(Boolean.class), any(Object[].class))).thenReturn(true);
        stubQueries();
        when(helperEligibility.checkAll(List.of(7L, 8L, 9L, 10L))).thenReturn(Map.of(
                7L, new HelperEligibilityService.Eligibility(true, List.of()),
                8L, new HelperEligibilityService.Eligibility(true, List.of()),
                9L, new HelperEligibilityService.Eligibility(true, List.of()),
                10L, new HelperEligibilityService.Eligibility(true, List.of())));
        var fresh = new Location(20, 85, 10, NOW.minusSeconds(5), NOW.minusSeconds(5), NOW.plusSeconds(55));
        var stale = new Location(20, 85, 10, NOW.minusSeconds(90), NOW.minusSeconds(90), NOW.minusSeconds(30));
        when(presence.readAll(List.of(7L, 8L, 9L, 10L), NOW)).thenReturn(Map.of(
                7L, new HelperMobilePresenceStore.Presence(true, NOW.plusSeconds(60), fresh),
                8L, new HelperMobilePresenceStore.Presence(false, null, null),
                9L, new HelperMobilePresenceStore.Presence(true, NOW.plusSeconds(60), stale),
                10L, new HelperMobilePresenceStore.Presence(true, NOW.plusSeconds(60), fresh)));
        when(directEligibility.evaluateDiscoveryCandidates(any(Collection.class), eq(1L), eq(2L),
                eq(new BigDecimal("20")), eq(new BigDecimal("85")), eq(NOW)))
                .thenAnswer(invocation -> {
                    Collection<DirectBookingEligibility.LiveCandidate> located = invocation.getArgument(0);
                    return located.stream().map(candidate -> new DirectBookingEligibility.CandidateDecision(
                            candidate.helperId(), true, true, false,
                            candidate.helperId() == 7L ? 160 : 85)).toList();
                });
    }

    @Test
    void filtersOfflineAndStaleHelpersAndPaginatesByServerDistance() {
        var first = service.list(101, 1, 2, new BigDecimal("20"), new BigDecimal("85"), 0, 1);
        var second = service.list(101, 1, 2, new BigDecimal("20"), new BigDecimal("85"), 1, 1);

        assertThat(first.totalElements()).isEqualTo(2);
        assertThat(first.totalPages()).isEqualTo(2);
        assertThat(first.content()).extracting("helperId").containsExactly(10L);
        assertThat(first.content().getFirst().approximateDistanceMeters()).isEqualTo(100);
        assertThat(first.content().getFirst().availableNow()).isTrue();
        assertThat(first.content().getFirst().directBookingEligible()).isTrue();
        assertThat(second.content()).extracting("helperId").containsExactly(7L);
        assertThat(second.content().getFirst().approximateDistanceMeters()).isEqualTo(200);
    }

    @Test
    void listsAvailableHelpersWithFallbackPricingWhenSupported() {
        DirectBookingFallbackPricing fallback = mock(DirectBookingFallbackPricing.class);
        when(fallback.isDirectBookingAvailable(1L, 2L, NOW)).thenReturn(true);
        var withFallback = new CustomerEligibleHelpersService(jdbc, helperEligibility, presence,
                directEligibility, fallback,
                new HelperMobileProperties(Duration.ofSeconds(120), Duration.ofSeconds(60),
                        Duration.ofSeconds(30), "dosth:helper-mobile:test:"),
                environment, Clock.fixed(NOW, ZoneOffset.UTC));

        var page = withFallback.list(101, 1, 2, new BigDecimal("20"), new BigDecimal("85"), 0, 20);

        assertThat(page.content()).extracting("helperId").containsExactly(10L, 7L);
        assertThat(page.content()).allSatisfy(helper -> {
            assertThat(helper.availableNow()).isTrue();
            assertThat(helper.directBookingEligible()).isTrue();
        });
    }

    @Test
    void listsAvailableHelpersWithoutPublishedConfigurationButDoesNotPromiseDirectBooking() {
        when(jdbc.queryForObject(contains("FROM service_configurations sc"), eq(Boolean.class),
                any(Object[].class))).thenReturn(false);

        var page = service.list(101, 1, 2, new BigDecimal("20"), new BigDecimal("85"), 0, 20);

        assertThat(page.content()).extracting("helperId").containsExactly(10L, 7L);
        assertThat(page.content()).allSatisfy(helper -> {
            assertThat(helper.availableNow()).isTrue();
            assertThat(helper.directBookingEligible()).isFalse();
        });
    }

    @Test
    void rejectsInvalidCoordinatesBeforeDatabaseWork() {
        assertThatThrownBy(() -> service.list(101, 1, 2, new BigDecimal("91"), new BigDecimal("85"), 0, 20))
                .isInstanceOf(com.dosth.backend.common.exception.ApiException.class);
    }

    @Test
    void acceptsClockSkewWithinToleranceAndRejectsMissingOrBeyondSkewFutureGps() {
        var skewed = new Location(20, 85, 10, NOW.plusSeconds(5), NOW, NOW.plusSeconds(60));
        var tooFarFuture = new Location(20, 85, 10, NOW.plusSeconds(61), NOW, NOW.plusSeconds(60));
        when(presence.readAll(List.of(7L, 8L, 9L, 10L), NOW)).thenReturn(Map.of(
                7L, new HelperMobilePresenceStore.Presence(true, NOW.plusSeconds(60), tooFarFuture),
                8L, new HelperMobilePresenceStore.Presence(true, NOW.plusSeconds(60), null),
                9L, new HelperMobilePresenceStore.Presence(false, null, null),
                10L, new HelperMobilePresenceStore.Presence(true, NOW.plusSeconds(60), skewed)));

        var page = service.list(101, 1, 2, new BigDecimal("20"), new BigDecimal("85"), 0, 20);

        assertThat(page.content()).extracting("helperId").containsExactly(10L);
        assertThat(page.totalElements()).isEqualTo(1);
    }

    @Test
    void excludesHelpersWithoutApprovedKycAndRejectsWrongTaskCategoryPairing() {
        when(helperEligibility.checkAll(List.of(7L, 8L, 9L, 10L))).thenReturn(Map.of(
                7L, new HelperEligibilityService.Eligibility(false, List.of("KYC_NOT_APPROVED")),
                8L, new HelperEligibilityService.Eligibility(false, List.of("HELPER_NOT_APPROVED")),
                9L, new HelperEligibilityService.Eligibility(false, List.of("ACCOUNT_INACTIVE")),
                10L, new HelperEligibilityService.Eligibility(false, List.of("DOCUMENTS_NOT_APPROVED_OR_UNAVAILABLE"))));
        var empty = service.list(101, 1, 2, new BigDecimal("20"), new BigDecimal("85"), 0, 20);
        assertThat(empty.content()).isEmpty();
        verify(presence, never()).readAll(List.of(7L, 8L, 9L, 10L), NOW);

        when(jdbc.queryForObject(contains("FROM tasks"), eq(Boolean.class), any(Object[].class))).thenReturn(false);
        assertThatThrownBy(() -> service.list(101, 1, 2, new BigDecimal("20"), new BigDecimal("85"), 0, 20))
                .isInstanceOf(com.dosth.backend.common.exception.ApiException.class)
                .hasMessageContaining("active task belonging to the requested category");
    }

    private void stubQueries() throws Exception {
        when(jdbc.query(anyString(), any(RowMapper.class), any(Object[].class))).thenAnswer(invocation -> {
            String sql = invocation.getArgument(0);
            @SuppressWarnings("unchecked") RowMapper<Object> mapper = invocation.getArgument(1);
            if (sql.contains("FROM helper_categories hc")) {
                Object[] args = (Object[]) invocation.getRawArguments()[2];
                if (((Number) args[2]).longValue() != 0) return List.of();
                return List.of(candidate(mapper, 7), candidate(mapper, 8), candidate(mapper, 9), candidate(mapper, 10));
            }
            throw new AssertionError("Unexpected discovery SQL: " + sql);
        });
    }

    private static Object candidate(RowMapper<Object> mapper, long id) throws Exception {
        var result = mock(java.sql.ResultSet.class);
        when(result.getLong("helper_id")).thenReturn(id);
        when(result.getLong("photo_size_bytes")).thenReturn(0L);
        when(result.getString("full_name")).thenReturn("Helper " + id);
        when(result.getInt("rating_count")).thenReturn(0);
        return mapper.mapRow(result, (int) id);
    }
}
