package com.dosth.backend.dynamic;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.dosth.backend.common.exception.ApiException;
import com.dosth.backend.config.HelperMobileProperties;
import com.dosth.backend.config.HelperWorkflowProperties;
import com.dosth.backend.config.ScheduledFulfilmentProperties;
import com.dosth.backend.dto.HelperWorkflowDtos.Booking;
import com.dosth.backend.service.CustomerEligibleHelpersService;
import com.dosth.backend.service.HelperEligibilityService;
import com.dosth.backend.service.HelperMobilePresenceStore;
import com.dosth.backend.service.HelperSchedulingService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.env.MockEnvironment;

class DirectScheduledServiceUnitTest {
    private final ObjectMapper json = new ObjectMapper();

    private static ScheduledFulfilmentProperties enabledScheduledProperties() {
        return new ScheduledFulfilmentProperties(
                true, true, Duration.ofHours(1), Duration.ofDays(7),
                Duration.ofMinutes(30), Duration.ofMinutes(60), Duration.ofMinutes(45),
                Duration.ofMinutes(10), Duration.ofMinutes(15), Duration.ofSeconds(60),
                Duration.ofMinutes(10), new BigDecimal("0.20"), new BigDecimal("0.40"),
                new BigDecimal("0.30"), new BigDecimal("0.30"));
    }

    private static HelperWorkflowProperties enabledWorkflowProperties() {
        return new HelperWorkflowProperties(
                true, true, 5000, 10, 3, 2,
                Duration.ofSeconds(60), Duration.ofMinutes(15),
                Duration.ofHours(24), Duration.ofMinutes(5),
                120, 5, false);
    }

    private static HelperMobileProperties defaultMobileProperties() {
        return new HelperMobileProperties(
                Duration.ofSeconds(120), Duration.ofSeconds(120),
                Duration.ofSeconds(30), "dosth:helper-mobile:");
    }

    @Test
    void formConfigReturnsScheduledFallbackAndSchedulingWindowMetadataWhenEnabled() {
        JdbcTemplate db = mock(JdbcTemplate.class);
        when(db.queryForList(anyString(), eq(20L), eq(30L))).thenReturn(List.of());
        DirectBookingFallbackPricing fallback = mock(DirectBookingFallbackPricing.class);
        ObjectNode def = json.createObjectNode().put("currency", "INR");
        def.putObject("duration").put("minimum", 1).put("maximum", 24).put("step", 0.5)
                .put("defaultValue", 1).put("unitLabel", "hours");
        def.putArray("fields");
        when(fallback.buildFallbackDefinition(eq(20L), eq(30L), any(Instant.class))).thenReturn(Optional.of(def));
        when(fallback.buildScheduledFallbackDefinition(eq(20L), eq(30L), any(Instant.class))).thenReturn(Optional.of(def));

        MockEnvironment env = new MockEnvironment().withProperty("dynamic.booking.scheduling-policy-approved", "true");
        CustomerServiceConfigurationController controller = new CustomerServiceConfigurationController(
                db, json, fallback, enabledScheduledProperties(), env);

        JsonNode result = controller.read(20L, 30L, "DIRECT");
        assertThat(result.path("supportsInstant").asBoolean()).isTrue();
        assertThat(result.path("supportsScheduled").asBoolean()).isTrue();
        assertThat(result.path("scheduling").path("minimum_advance_seconds").asLong()).isEqualTo(3600L);
        assertThat(result.path("scheduling").path("horizon_seconds").asLong()).isEqualTo(604800L);
    }

    @Test
    void formConfigDisablesScheduledFallbackWhenSchedulingPolicyNotApproved() {
        JdbcTemplate db = mock(JdbcTemplate.class);
        when(db.queryForList(anyString(), eq(20L), eq(30L))).thenReturn(List.of());
        DirectBookingFallbackPricing fallback = mock(DirectBookingFallbackPricing.class);
        ObjectNode def = json.createObjectNode().put("currency", "INR");
        def.putObject("duration").put("minimum", 1).put("maximum", 24).put("step", 0.5)
                .put("defaultValue", 1).put("unitLabel", "hours");
        def.putArray("fields");
        when(fallback.buildFallbackDefinition(eq(20L), eq(30L), any(Instant.class))).thenReturn(Optional.of(def));
        when(fallback.buildScheduledFallbackDefinition(eq(20L), eq(30L), any(Instant.class))).thenReturn(Optional.of(def));

        MockEnvironment env = new MockEnvironment().withProperty("dynamic.booking.scheduling-policy-approved", "false");
        CustomerServiceConfigurationController controller = new CustomerServiceConfigurationController(
                db, json, fallback, enabledScheduledProperties(), env);

        JsonNode result = controller.read(20L, 30L, "DIRECT");
        assertThat(result.path("supportsInstant").asBoolean()).isTrue();
        assertThat(result.path("supportsScheduled").asBoolean()).isFalse();
        assertThat(result.has("scheduling")).isFalse();
    }

    @Test
    void formConfigAddsSchedulingMetadataOnPublishedScheduledConfiguration() {
        JdbcTemplate db = mock(JdbcTemplate.class);
        when(db.queryForList(anyString(), eq(20L), eq(30L))).thenReturn(List.of(Map.of(
                "schema_version", 1,
                "pricing_model", "HOURLY",
                "supports_instant", true,
                "supports_scheduled", true,
                "definition", "{\"currency\":\"INR\",\"duration\":{\"minimum\":1,\"maximum\":4,\"step\":0.5,\"defaultValue\":1,\"unitLabel\":\"hours\"},\"fields\":[]}")));
        CustomerServiceConfigurationController controller = new CustomerServiceConfigurationController(
                db, json, mock(DirectBookingFallbackPricing.class), enabledScheduledProperties(),
                new MockEnvironment().withProperty("dynamic.booking.scheduling-policy-approved", "true"));

        JsonNode result = controller.read(20L, 30L, "DIRECT");
        assertThat(result.path("supportsScheduled").asBoolean()).isTrue();
        assertThat(result.path("scheduling").path("minimum_advance_seconds").asLong()).isEqualTo(3600L);
        assertThat(result.path("scheduling").path("horizon_seconds").asLong()).isEqualTo(604800L);
    }

    @Test
    void directBookingEligibilityFailsClosedWhenScheduledFulfilmentDisabled() {
        HelperSchedulingService scheduling = mock(HelperSchedulingService.class);
        DirectBookingEligibility eligibility = new DirectBookingEligibility(
                mock(JdbcTemplate.class), mock(HelperEligibilityService.class),
                mock(HelperMobilePresenceStore.class), defaultMobileProperties(),
                enabledWorkflowProperties(), scheduling, ScheduledFulfilmentProperties.defaults());

        assertThatThrownBy(() -> eligibility.requireScheduledEligible(
                42L, 3L, 11L, 19L, new BigDecimal("20"), new BigDecimal("85"),
                BigDecimal.ONE, Instant.parse("2026-12-30T10:00:00Z"), Instant.parse("2026-12-29T10:00:00Z")))
                .isInstanceOfSatisfying(ApiException.class,
                        e -> assertThat(e.getCode()).isEqualTo("SCHEDULED_FULFILMENT_NOT_ENABLED"));
    }

    @Test
    void directBookingEligibilityDelegatesScheduleAvailabilityThroughSharedSeam() {
        JdbcTemplate db = mock(JdbcTemplate.class);
        HelperEligibilityService helperEligibility = mock(HelperEligibilityService.class);
        HelperSchedulingService scheduling = mock(HelperSchedulingService.class);
        Instant now = Instant.parse("2026-12-29T10:00:00Z");
        Instant scheduledAt = Instant.parse("2026-12-30T10:00:00Z");

        when(helperEligibility.check(42L)).thenReturn(new HelperEligibilityService.Eligibility(true, List.of()));
        when(db.queryForObject(anyString(), eq(Boolean.class), any(Object[].class))).thenReturn(true);
        when(scheduling.available(eq(42L), any(Booking.class), eq(now))).thenReturn(false);

        DirectBookingEligibility eligibility = new DirectBookingEligibility(
                db, helperEligibility, mock(HelperMobilePresenceStore.class),
                defaultMobileProperties(), enabledWorkflowProperties(),
                scheduling, enabledScheduledProperties());

        assertThatThrownBy(() -> eligibility.requireScheduledEligible(
                42L, 3L, 11L, 19L, new BigDecimal("20"), new BigDecimal("85"),
                BigDecimal.ONE, scheduledAt, now))
                .isInstanceOfSatisfying(ApiException.class,
                        e -> assertThat(e.getCode()).isEqualTo("HELPER_UNAVAILABLE"));
        verify(scheduling).available(eq(42L), any(Booking.class), eq(now));
    }

    @Test
    @SuppressWarnings("unchecked")
    void scheduledDiscoveryExcludesHelpersRejectedBySharedSchedulingSeam() throws Exception {
        JdbcTemplate db = mock(JdbcTemplate.class);
        HelperEligibilityService helperEligibility = mock(HelperEligibilityService.class);
        HelperSchedulingService scheduling = mock(HelperSchedulingService.class);
        Instant now = Instant.parse("2026-12-29T10:00:00Z");
        Instant scheduledAt = Instant.parse("2026-12-30T10:00:00Z");

        DirectBookingEligibility directEligibility = new DirectBookingEligibility(
                db, helperEligibility, mock(HelperMobilePresenceStore.class),
                defaultMobileProperties(), enabledWorkflowProperties(),
                scheduling, enabledScheduledProperties());

        when(db.queryForObject(anyString(), eq(Boolean.class), any(Object[].class))).thenReturn(true);
        java.sql.ResultSet rs = mock(java.sql.ResultSet.class);
        when(rs.getLong("helper_id")).thenReturn(42L);
        when(rs.getString("full_name")).thenReturn("Buffer Helper");
        when(rs.getLong("photo_size_bytes")).thenReturn(0L);
        when(rs.wasNull()).thenReturn(true);
        when(rs.getBigDecimal("rating_average")).thenReturn(new BigDecimal("4.8"));
        when(rs.getInt("rating_count")).thenReturn(5);
        when(rs.getDouble("distance_meters")).thenReturn(150.0);
        when(db.query(anyString(), any(org.springframework.jdbc.core.RowMapper.class), any(Object[].class)))
                .thenAnswer(inv -> {
                    org.springframework.jdbc.core.RowMapper<?> mapper = inv.getArgument(1);
                    return List.of(mapper.mapRow(rs, 0));
                });
        when(helperEligibility.checkAll(List.of(42L)))
                .thenReturn(Map.of(42L, new HelperEligibilityService.Eligibility(true, List.of())));
        when(scheduling.available(eq(List.of(42L)), any(Booking.class), eq(now))).thenReturn(Set.of());

        CustomerEligibleHelpersService service = new CustomerEligibleHelpersService(
                db, helperEligibility, mock(HelperMobilePresenceStore.class), directEligibility,
                null, defaultMobileProperties(),
                new MockEnvironment()
                        .withProperty("dynamic.booking.quote-policy-approved", "true")
                        .withProperty("dynamic.booking.confirmation-policy-approved", "true")
                        .withProperty("dynamic.booking.scheduling-policy-approved", "true"),
                java.time.Clock.fixed(now, java.time.ZoneOffset.UTC),
                scheduling, enabledScheduledProperties());

        var page = service.list(7L, 3L, 11L, new BigDecimal("20"), new BigDecimal("85"),
                0, 20, "SCHEDULED", scheduledAt, BigDecimal.ONE);
        assertThat(page.totalElements()).isZero();
        verify(scheduling).available(eq(List.of(42L)), any(Booking.class), eq(now));

        Booking candidate = new Booking(0L, 0L, null, 3L, "", "SCHEDULED", "SEARCHING", "",
                20.0, 85.0, scheduledAt, BigDecimal.ONE, BigDecimal.ZERO, null, null, 0, null);
        when(scheduling.available(42L, candidate, now)).thenReturn(false);
        assertThat(directEligibility.isAvailableForScheduledInterval(42L, candidate, now)).isFalse();
        verify(scheduling).available(42L, candidate, now);
    }
}
