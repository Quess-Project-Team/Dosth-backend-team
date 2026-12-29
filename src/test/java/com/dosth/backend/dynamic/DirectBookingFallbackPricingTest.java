package com.dosth.backend.dynamic;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import com.dosth.backend.config.PaymentProperties;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.mock.env.MockEnvironment;

class DirectBookingFallbackPricingTest {
    private static final Instant NOW = Instant.parse("2026-12-23T10:00:00Z");
    private final ObjectMapper json = new ObjectMapper();
    private final ServiceConfigurationValidator validator =
            new ServiceConfigurationValidator(new DynamicFieldValidation());

    @Test
    void usesPublishedConfigSupportsInstantAndNeverOverridesFalse() {
        StubJdbc jdbc = new StubJdbc();
        jdbc.published = new DirectBookingFallbackPricing.PublishedState(true, 10L, 20L, true, 2);
        jdbc.rate = new DirectBookingFallbackPricing.ActiveRate(1L, new BigDecimal("300.00"),
                BigDecimal.ONE, BigDecimal.TEN, NOW);
        DirectBookingFallbackPricing pricing = new DirectBookingFallbackPricing(jdbc, approvedEnv(), payment("INR"), json);

        assertThat(pricing.isDirectBookingAvailable(3, 11, NOW)).isTrue();
        assertThat(pricing.supportsInstantFallback(3, 11, NOW)).isFalse();

        jdbc.published = new DirectBookingFallbackPricing.PublishedState(true, 10L, 20L, false, 2);
        assertThat(pricing.isDirectBookingAvailable(3, 11, NOW)).isFalse();
        assertThat(pricing.supportsInstantFallback(3, 11, NOW)).isFalse();
        assertThat(pricing.buildFallbackDefinition(3, 11, NOW)).isEmpty();
    }

    @Test
    void enablesValidHourlyFallbackWhenNoPublishedConfigExists() {
        StubJdbc jdbc = new StubJdbc();
        jdbc.published = null;
        jdbc.rate = new DirectBookingFallbackPricing.ActiveRate(5L, new BigDecimal("350.00"),
                new BigDecimal("1.5"), new BigDecimal("12.00"), NOW);
        DirectBookingFallbackPricing pricing = new DirectBookingFallbackPricing(jdbc, approvedEnv(), payment("INR"), json);

        assertThat(pricing.isDirectBookingAvailable(3, 11, NOW)).isTrue();
        assertThat(pricing.supportsInstantFallback(3, 11, NOW)).isTrue();
        Optional<ObjectNode> def = pricing.buildFallbackDefinition(3, 11, NOW);
        assertThat(def).isPresent();
        validator.validate("HOURLY", def.get());
        assertThat(def.get().path("currency").asText()).isEqualTo("INR");
        assertThat(def.get().path("duration").path("minimum").decimalValue()).isEqualByComparingTo("1.5");
        assertThat(def.get().path("duration").path("step").decimalValue()).isEqualByComparingTo("0.5");
    }

    @Test
    void enablesScheduledHourlyFallbackWhenNoPublishedConfigurationExists() {
        StubJdbc jdbc = new StubJdbc();
        jdbc.published = null;
        jdbc.rate = new DirectBookingFallbackPricing.ActiveRate(5L, new BigDecimal("350.00"),
                new BigDecimal("1.5"), new BigDecimal("12.00"), NOW);
        DirectBookingFallbackPricing pricing = new DirectBookingFallbackPricing(jdbc, approvedEnv(), payment("INR"), json);

        assertThat(pricing.supportsScheduledFallback(3, 11, NOW)).isTrue();
        ObjectNode def = pricing.buildScheduledFallbackDefinition(3, 11, NOW).orElseThrow();
        validator.validate("HOURLY", def);
        assertThat(def.path("currency").asText()).isEqualTo("INR");
        assertThat(def.path("duration").path("minimum").decimalValue()).isEqualByComparingTo("1.5");
    }

    @Test
    void activePublishedConfigurationPreventsScheduledFallbackWhenSchedulingIsDisabled() {
        StubJdbc jdbc = new StubJdbc();
        jdbc.published = new DirectBookingFallbackPricing.PublishedState(true, 10L, 20L, true, false, 2);
        jdbc.rate = new DirectBookingFallbackPricing.ActiveRate(5L, new BigDecimal("350.00"),
                new BigDecimal("1.5"), new BigDecimal("12.00"), NOW);
        DirectBookingFallbackPricing pricing = new DirectBookingFallbackPricing(jdbc, approvedEnv(), payment("INR"), json);

        assertThat(pricing.supportsScheduledFallback(3, 11, NOW)).isFalse();
        assertThat(pricing.buildScheduledFallbackDefinition(3, 11, NOW)).isEmpty();
    }

    @Test
    void adjustsStepForNonHalfHourMinimumAndStillPassesValidator() {
        StubJdbc jdbc = new StubJdbc();
        jdbc.rate = new DirectBookingFallbackPricing.ActiveRate(5L, new BigDecimal("350.00"),
                new BigDecimal("1.25"), new BigDecimal("10.00"), NOW);
        DirectBookingFallbackPricing pricing = new DirectBookingFallbackPricing(jdbc, approvedEnv(), payment("INR"), json);

        ObjectNode def = pricing.buildFallbackDefinition(3, 11, NOW).orElseThrow();
        validator.validate("HOURLY", def);
        assertThat(def.path("duration").path("step").decimalValue()).isEqualByComparingTo("0.01");
    }

    @Test
    void rejectsFallbackWhenPolicyDisabledOrRateMissingOrCurrencyInvalid() {
        StubJdbc jdbc = new StubJdbc();
        jdbc.rate = new DirectBookingFallbackPricing.ActiveRate(5L, new BigDecimal("300.00"),
                BigDecimal.ONE, BigDecimal.TEN, NOW);

        DirectBookingFallbackPricing unapproved = new DirectBookingFallbackPricing(
                jdbc, new MockEnvironment().withProperty("dynamic.booking.pricing-approved", "false"),
                payment("INR"), json);
        assertThat(unapproved.isDirectBookingAvailable(3, 11, NOW)).isFalse();

        DirectBookingFallbackPricing badCurrency = new DirectBookingFallbackPricing(
                jdbc, approvedEnv(), payment("invalid"), json);
        assertThat(badCurrency.isDirectBookingAvailable(3, 11, NOW)).isFalse();

        jdbc.rate = null;
        DirectBookingFallbackPricing noRate = new DirectBookingFallbackPricing(
                jdbc, approvedEnv(), payment("INR"), json);
        assertThat(noRate.isDirectBookingAvailable(3, 11, NOW)).isFalse();
        assertThat(noRate.buildFallbackDefinition(3, 11, NOW)).isEmpty();
    }

    private static MockEnvironment approvedEnv() {
        return new MockEnvironment().withProperty("dynamic.booking.pricing-approved", "true");
    }

    private static PaymentProperties payment(String currency) {
        PaymentProperties props = new PaymentProperties();
        props.getGateway().setCurrency(currency);
        props.getFee().setEstimatePercent(new BigDecimal("2.00"));
        props.getFee().setGstPercentOnFee(new BigDecimal("18.00"));
        return props;
    }

    private static final class StubJdbc extends JdbcTemplate {
        DirectBookingFallbackPricing.PublishedState published;
        DirectBookingFallbackPricing.ActiveRate rate;

        @Override
        @SuppressWarnings("unchecked")
        public <T> List<T> query(String sql, RowMapper<T> rowMapper, Object... args) {
            if (sql.contains("FROM service_configurations sc")) {
                return published == null ? List.of() : List.of((T) published);
            }
            if (sql.contains("FROM category_rates")) {
                return rate == null ? List.of() : List.of((T) rate);
            }
            throw new AssertionError("Unexpected SQL: " + sql);
        }
    }
}
