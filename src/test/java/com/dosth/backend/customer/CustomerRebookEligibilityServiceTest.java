package com.dosth.backend.customer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.dosth.backend.common.exception.ApiException;
import com.dosth.backend.config.HelperMobileProperties;
import com.dosth.backend.config.HelperWorkflowProperties;
import com.dosth.backend.dto.HelperMobileDtos.Location;
import com.dosth.backend.dto.CustomerPreviousHelperDtos.EligibleCategory;
import com.dosth.backend.dto.CustomerPreviousHelperDtos.EligibleTask;
import com.dosth.backend.dynamic.DirectBookingEligibility;
import com.dosth.backend.service.CustomerRebookEligibilityService;
import com.dosth.backend.service.HelperDirectOfferCatalog;
import com.dosth.backend.service.HelperEligibilityService;
import com.dosth.backend.service.HelperMobilePresenceStore;
import java.math.BigDecimal;
import java.sql.Array;
import java.sql.ResultSet;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.core.env.Environment;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

class CustomerRebookEligibilityServiceTest {
    private static final Instant NOW = Instant.parse("2026-12-24T10:00:00Z");

    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final HelperMobilePresenceStore presence = mock(HelperMobilePresenceStore.class);
    private final HelperEligibilityService eligibility = mock(HelperEligibilityService.class);
    private final DirectBookingEligibility directEligibility = mock(DirectBookingEligibility.class);
    private final HelperDirectOfferCatalog offerCatalog = mock(HelperDirectOfferCatalog.class);
    private final HelperMobileProperties mobile = new HelperMobileProperties(
            Duration.ofSeconds(120), Duration.ofSeconds(120), Duration.ofSeconds(30),
            "dosth:helper-mobile:test:", Duration.ofSeconds(60));
    private final Environment environment = mock(Environment.class);
    private CustomerRebookEligibilityService service;

    @BeforeEach
    void setUp() {
        service = new CustomerRebookEligibilityService(
                jdbc, presence, eligibility, directEligibility, offerCatalog, mobile, environment,
                Clock.fixed(NOW, ZoneOffset.UTC));
        when(environment.getProperty("dynamic.booking.quote-policy-approved", Boolean.class, false)).thenReturn(true);
        when(environment.getProperty("dynamic.booking.confirmation-policy-approved", Boolean.class, false)).thenReturn(true);
        when(jdbc.queryForObject(anyString(), eq(Boolean.class), eq(101L))).thenReturn(true);
    }

    @Test
    void rejectsUnapprovedPoliciesAndRedisFailuresWithServiceUnavailable() throws Exception {
        when(environment.getProperty("dynamic.booking.quote-policy-approved", Boolean.class, false)).thenReturn(false);
        assertThatThrownBy(() -> service.check(101L, 7L, new BigDecimal("20"), new BigDecimal("85")))
                .isInstanceOfSatisfying(ApiException.class, e -> {
                    assertThat(e.getStatus()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
                    assertThat(e.getCode()).isEqualTo("QUOTE_POLICY_UNAPPROVED");
                });

        when(environment.getProperty("dynamic.booking.quote-policy-approved", Boolean.class, false)).thenReturn(true);
        when(environment.getProperty("dynamic.booking.confirmation-policy-approved", Boolean.class, false)).thenReturn(false);
        assertThatThrownBy(() -> service.check(101L, 7L, new BigDecimal("20"), new BigDecimal("85")))
                .isInstanceOfSatisfying(ApiException.class, e -> {
                    assertThat(e.getStatus()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
                    assertThat(e.getCode()).isEqualTo("CONFIRMATION_POLICY_UNAPPROVED");
                });

        when(environment.getProperty("dynamic.booking.confirmation-policy-approved", Boolean.class, false)).thenReturn(true);
        var disabledWorkflow = new HelperWorkflowProperties(false, false, 0, 0, 0, 0,
                Duration.ZERO, Duration.ZERO, Duration.ZERO, Duration.ZERO, 120, 5, false);
        var disabledDirect = new DirectBookingEligibility(jdbc, eligibility, presence, mobile, disabledWorkflow);
        var withDisabledDispatch = new CustomerRebookEligibilityService(
                jdbc, presence, eligibility, disabledDirect, offerCatalog, mobile, environment,
                Clock.fixed(NOW, ZoneOffset.UTC));
        assertThatThrownBy(() -> withDisabledDispatch.check(101L, 7L, new BigDecimal("20"), new BigDecimal("85")))
                .isInstanceOfSatisfying(ApiException.class, e -> {
                    assertThat(e.getStatus()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
                    assertThat(e.getCode()).isEqualTo("DIRECT_DISPATCH_UNAVAILABLE");
                });
        verify(presence, never()).read(7L, NOW);
    }

    @Test
    void returnsAllApplicableReasonsWhenMultipleFailuresApplySimultaneously() throws Exception {
        stubHistoryRow();
        when(eligibility.check(7L)).thenReturn(new HelperEligibilityService.Eligibility(false, List.of("HELPER_NOT_APPROVED")));
        var fresh = new Location(20, 85, 5, NOW.minusSeconds(5), NOW.minusSeconds(5), NOW.plusSeconds(115));
        when(presence.read(7L, NOW)).thenReturn(new HelperMobilePresenceStore.Presence(true, NOW.plusSeconds(120), fresh));
        when(directEligibility.isWithinCoverage(20d, 85d, new BigDecimal("20"), new BigDecimal("85"))).thenReturn(false);
        when(directEligibility.hasBusyConflict(7L, NOW, NOW.plusSeconds(1))).thenReturn(true);
        when(offerCatalog.eligibleCategories(7L, NOW)).thenReturn(List.of());

        var response = service.check(101L, 7L, new BigDecimal("20"), new BigDecimal("85"));

        assertThat(response.eligible()).isFalse();
        assertThat(response.reasons()).containsExactly("HELPER_NOT_APPROVED", "OUT_OF_COVERAGE", "BUSY", "NO_ELIGIBLE_TASKS");
    }

    @Test
    void propagatesRedisUnavailable503() throws Exception {
        stubHistoryRow();
        when(eligibility.check(7L)).thenReturn(new HelperEligibilityService.Eligibility(true, List.of()));
        when(presence.read(7L, NOW)).thenThrow(new ApiException(
                HttpStatus.SERVICE_UNAVAILABLE, "HELPER_PRESENCE_UNAVAILABLE", "Helper availability is temporarily unavailable"));

        assertThatThrownBy(() -> service.check(101L, 7L, new BigDecimal("20"), new BigDecimal("85")))
                .isInstanceOfSatisfying(ApiException.class, e -> {
                    assertThat(e.getStatus()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
                    assertThat(e.getCode()).isEqualTo("HELPER_PRESENCE_UNAVAILABLE");
                });
    }

    @SuppressWarnings("unchecked")
    private void stubHistoryRow() throws Exception {
        ResultSet rs = mock(ResultSet.class);
        when(rs.getLong("helper_id")).thenReturn(7L);
        when(rs.getLong("photo_size_bytes")).thenReturn(0L);
        when(rs.wasNull()).thenReturn(true);
        when(rs.getString("full_name")).thenReturn("Asha");
        when(rs.getString("account_status")).thenReturn("ACTIVE");
        when(rs.getString("approval_status")).thenReturn("APPROVED");
        when(rs.getBigDecimal("rating_average")).thenReturn(new BigDecimal("4.80"));
        when(rs.getInt("rating_count")).thenReturn(10);
        when(rs.getLong("category_id")).thenReturn(4L);
        when(rs.getString("category_name")).thenReturn("Cleaning");
        Array taskIds = mock(Array.class);
        when(taskIds.getArray()).thenReturn(new Object[]{11L});
        Array taskNames = mock(Array.class);
        when(taskNames.getArray()).thenReturn(new Object[]{"Deep Cleaning"});
        when(rs.getArray("task_ids")).thenReturn(taskIds);
        when(rs.getArray("task_names")).thenReturn(taskNames);
        when(jdbc.query(anyString(), org.mockito.ArgumentMatchers.<RowMapper<Object>>any(), eq(101L), eq(7L)))
                .thenAnswer(inv -> List.of(inv.<RowMapper<Object>>getArgument(1).mapRow(rs, 0)));
    }
}
