package com.dosth.backend.dynamic;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.dosth.backend.common.exception.ApiException;
import com.dosth.backend.dto.CustomerMobileDtos.CategoryFormConfigResponse;
import com.dosth.backend.promotions.PromotionalDiscounts;
import com.dosth.backend.repository.CustomerCatalogRepository;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.core.env.Environment;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.jdbc.core.JdbcTemplate;

/** Direct quote contract checks use only mocks and an in-memory JDBC stub. */
class BookingQuoteDirectAssignmentTest {
    private static final Instant NOW = Instant.parse("2026-12-21T09:00:00Z");
    private static final long CUSTOMER = 7;
    private static final long SELECTED_HELPER = 91;
    private static final BigDecimal LATITUDE = new BigDecimal("20.001");
    private static final BigDecimal LONGITUDE = new BigDecimal("85.001");

    @Test
    void instantDirectQuoteValidatesAndPersistsTheSelectedHelper() throws Exception {
        QuoteJdbc jdbc = new QuoteJdbc();
        DirectBookingEligibility eligibility = mock(DirectBookingEligibility.class);
        DynamicPricingEngine pricing = mock(DynamicPricingEngine.class);
        when(pricing.price(eq(3L), eq("HOURLY"), any(JsonNode.class), any(JsonNode.class)))
                .thenReturn(new DynamicPricingEngine.Price("INR", 30000, 0, 0, 0, 30000, List.of()));
        CustomerCatalogRepository catalog = mock(CustomerCatalogRepository.class);
        when(catalog.getCategoryFormConfig(3L)).thenReturn(java.util.Optional.of(
                new CategoryFormConfigResponse(3L, "Cleaning", new BigDecimal("300.00"),
                        BigDecimal.ONE, BigDecimal.TEN, true, true)));

        ObjectMapper json = new ObjectMapper().registerModule(new com.fasterxml.jackson.datatype.jsr310.JavaTimeModule());
        BookingQuoteService service = service(jdbc, eligibility, pricing, catalog, json, environment());
        BookingQuoteService.Quote quote = service.create(CUSTOMER, request("INSTANT", "DIRECT", SELECTED_HELPER, null));

        assertThat(quote.assignmentMode()).isEqualTo("DIRECT");
        assertThat(quote.selectedHelperId()).isEqualTo(SELECTED_HELPER);
        verify(eligibility).requireEligible(eq(SELECTED_HELPER), eq(3L), eq(11L), eq(Long.valueOf(19L)),
                eq(LATITUDE), eq(LONGITUDE), eq(BigDecimal.ONE), eq(NOW));
        JsonNode context = json.readTree(jdbc.savedContext);
        assertThat(context.path("assignmentMode").asText()).isEqualTo("DIRECT");
        assertThat(context.path("selectedHelperId").asLong()).isEqualTo(SELECTED_HELPER);
    }

    @Test
    void instantDirectFallbackQuoteSucceedsWithoutPublishedConfiguration() throws Exception {
        QuoteJdbc jdbc = new QuoteJdbc(false);
        DirectBookingEligibility eligibility = mock(DirectBookingEligibility.class);
        DynamicPricingEngine pricing = mock(DynamicPricingEngine.class);
        when(pricing.price(eq(3L), eq("HOURLY"), any(JsonNode.class), any(JsonNode.class)))
                .thenReturn(new DynamicPricingEngine.Price("INR", 30000, 600, 108, 0, 30708, List.of()));
        CustomerCatalogRepository catalog = mock(CustomerCatalogRepository.class);
        when(catalog.getCategoryFormConfig(3L)).thenReturn(java.util.Optional.of(
                new CategoryFormConfigResponse(3L, "Cleaning", new BigDecimal("300.00"),
                        BigDecimal.ONE, BigDecimal.TEN, true, true)));
        DirectBookingFallbackPricing fallback = mock(DirectBookingFallbackPricing.class);
        ObjectMapper json = new ObjectMapper().registerModule(new com.fasterxml.jackson.datatype.jsr310.JavaTimeModule());
        var fallbackDef = json.createObjectNode().put("currency", "INR");
        fallbackDef.putObject("duration").put("minimum", 1).put("maximum", 24).put("step", 0.5)
                .put("defaultValue", 1).put("unitLabel", "hours");
        fallbackDef.putArray("fields");
        when(fallback.buildFallbackDefinition(eq(3L), eq(11L), eq(NOW)))
                .thenReturn(java.util.Optional.of(fallbackDef));

        MockEnvironment env = environment().withProperty("dynamic.booking.pricing-approved", "true");
        BookingQuoteService service = new BookingQuoteService(jdbc, json, env, pricing, new DynamicFieldValidation(),
                catalog, new DynamicBookingClock(Clock.fixed(NOW, ZoneOffset.UTC)),
                mock(PromotionalDiscounts.class), eligibility, fallback);

        BookingQuoteService.Quote quote = service.create(CUSTOMER, request("INSTANT", "DIRECT", SELECTED_HELPER, null));
        assertThat(quote.assignmentMode()).isEqualTo("DIRECT");
        assertThat(quote.selectedHelperId()).isEqualTo(SELECTED_HELPER);
        assertThat(quote.pricingModel()).isEqualTo("HOURLY");
        assertThat(jdbc.savedConfigurationId).isNull();
        assertThat(jdbc.savedRevisionId).isNull();
        assertThat(jdbc.savedPricingSource).isEqualTo(DirectBookingFallbackPricing.SOURCE_CATEGORY_RATE_FALLBACK);
        verify(eligibility).requireEligible(eq(SELECTED_HELPER), eq(3L), eq(11L), isNull(),
                eq(LATITUDE), eq(LONGITUDE), eq(BigDecimal.ONE), eq(NOW));
    }

    @Test
    void scheduledDirectQuoteValidatesScheduledEligibilityAndPersistsSelectedHelper() throws Exception {
        QuoteJdbc jdbc = new QuoteJdbc();
        DirectBookingEligibility eligibility = mock(DirectBookingEligibility.class);
        DynamicPricingEngine pricing = mock(DynamicPricingEngine.class);
        when(pricing.price(eq(3L), eq("HOURLY"), any(JsonNode.class), any(JsonNode.class)))
                .thenReturn(new DynamicPricingEngine.Price("INR", 30000, 0, 0, 0, 30000, List.of()));
        CustomerCatalogRepository catalog = mock(CustomerCatalogRepository.class);
        when(catalog.getCategoryFormConfig(3L)).thenReturn(java.util.Optional.of(
                new CategoryFormConfigResponse(3L, "Cleaning", new BigDecimal("300.00"),
                        BigDecimal.ONE, BigDecimal.TEN, true, true)));

        ObjectMapper json = new ObjectMapper().registerModule(new com.fasterxml.jackson.datatype.jsr310.JavaTimeModule());
        Instant scheduledAt = NOW.plusSeconds(7200);
        MockEnvironment env = environment()
                .withProperty("dynamic.booking.scheduling-policy-approved", "true")
                .withProperty("dynamic.booking.scheduling-horizon", "P7D");
        BookingQuoteService service = service(jdbc, eligibility, pricing, catalog, json, env);
        BookingQuoteService.Quote quote = service.create(CUSTOMER,
                request("SCHEDULED", "DIRECT", SELECTED_HELPER, scheduledAt));

        assertThat(quote.assignmentMode()).isEqualTo("DIRECT");
        assertThat(quote.bookingMode()).isEqualTo("SCHEDULED");
        assertThat(quote.selectedHelperId()).isEqualTo(SELECTED_HELPER);
        verify(eligibility).requireDirectScheduledBookingEnabled();
        verify(eligibility).requireScheduledEligible(eq(SELECTED_HELPER), eq(3L), eq(11L), eq(Long.valueOf(19L)),
                eq(LATITUDE), eq(LONGITUDE), eq(BigDecimal.ONE), eq(scheduledAt), eq(NOW));
        verify(eligibility, never()).requireEligible(anyLong(), anyLong(), anyLong(), any(), any(), any(), any(), any());
    }

    @Test
    void scheduledDirectQuoteFailsClosedWhenScheduledFulfilmentIsDisabled() {
        DirectBookingEligibility eligibility = mock(DirectBookingEligibility.class);
        doThrow(new ApiException(org.springframework.http.HttpStatus.SERVICE_UNAVAILABLE,
                "SCHEDULED_FULFILMENT_NOT_ENABLED", "Scheduled fulfilment is not active"))
                .when(eligibility).requireDirectScheduledBookingEnabled();
        BookingQuoteService service = service(new QuoteJdbc(), eligibility,
                mock(DynamicPricingEngine.class), mock(CustomerCatalogRepository.class),
                new ObjectMapper(), environment());

        assertThatThrownBy(() -> service.create(CUSTOMER,
                request("SCHEDULED", "DIRECT", SELECTED_HELPER, NOW.plusSeconds(3600))))
                .isInstanceOfSatisfying(ApiException.class,
                        error -> assertThat(error.getCode()).isEqualTo("SCHEDULED_FULFILMENT_NOT_ENABLED"));
    }

    @Test
    void scheduledDirectFallbackQuoteSucceedsWithoutPublishedConfiguration() throws Exception {
        QuoteJdbc jdbc = new QuoteJdbc(false);
        DirectBookingEligibility eligibility = mock(DirectBookingEligibility.class);
        DynamicPricingEngine pricing = mock(DynamicPricingEngine.class);
        when(pricing.price(eq(3L), eq("HOURLY"), any(JsonNode.class), any(JsonNode.class)))
                .thenReturn(new DynamicPricingEngine.Price("INR", 30000, 600, 108, 0, 30708, List.of()));
        CustomerCatalogRepository catalog = mock(CustomerCatalogRepository.class);
        when(catalog.getCategoryFormConfig(3L)).thenReturn(java.util.Optional.of(
                new CategoryFormConfigResponse(3L, "Cleaning", new BigDecimal("300.00"),
                        BigDecimal.ONE, BigDecimal.TEN, true, true)));
        DirectBookingFallbackPricing fallback = mock(DirectBookingFallbackPricing.class);
        ObjectMapper json = new ObjectMapper().registerModule(new com.fasterxml.jackson.datatype.jsr310.JavaTimeModule());
        var fallbackDef = json.createObjectNode().put("currency", "INR");
        fallbackDef.putObject("duration").put("minimum", 1).put("maximum", 24).put("step", 0.5)
                .put("defaultValue", 1).put("unitLabel", "hours");
        fallbackDef.putArray("fields");
        Instant scheduledAt = NOW.plusSeconds(7200);
        when(fallback.buildScheduledFallbackDefinition(eq(3L), eq(11L), eq(NOW)))
                .thenReturn(java.util.Optional.of(fallbackDef));

        MockEnvironment env = environment()
                .withProperty("dynamic.booking.pricing-approved", "true")
                .withProperty("dynamic.booking.scheduling-policy-approved", "true")
                .withProperty("dynamic.booking.scheduling-horizon", "P7D");
        BookingQuoteService service = new BookingQuoteService(jdbc, json, env, pricing, new DynamicFieldValidation(),
                catalog, new DynamicBookingClock(Clock.fixed(NOW, ZoneOffset.UTC)),
                mock(PromotionalDiscounts.class), eligibility, fallback);

        BookingQuoteService.Quote quote = service.create(CUSTOMER,
                request("SCHEDULED", "DIRECT", SELECTED_HELPER, scheduledAt));
        assertThat(quote.assignmentMode()).isEqualTo("DIRECT");
        assertThat(quote.bookingMode()).isEqualTo("SCHEDULED");
        assertThat(quote.selectedHelperId()).isEqualTo(SELECTED_HELPER);
        assertThat(jdbc.savedConfigurationId).isNull();
        assertThat(jdbc.savedPricingSource).isEqualTo(DirectBookingFallbackPricing.SOURCE_CATEGORY_RATE_FALLBACK);
        verify(eligibility).requireScheduledEligible(eq(SELECTED_HELPER), eq(3L), eq(11L), isNull(),
                eq(LATITUDE), eq(LONGITUDE), eq(BigDecimal.ONE), eq(scheduledAt), eq(NOW));
    }

    @Test
    void directRequiresSelectedHelperAndAutomaticRejectsOne() {
        BookingQuoteService service = service(new QuoteJdbc(), mock(DirectBookingEligibility.class),
                mock(DynamicPricingEngine.class), mock(CustomerCatalogRepository.class), new ObjectMapper(), environment());

        assertThatThrownBy(() -> service.create(CUSTOMER, request("INSTANT", "DIRECT", null, null)))
                .isInstanceOfSatisfying(ApiException.class,
                        error -> assertThat(error.getCode()).isEqualTo("INVALID_SELECTED_HELPER"));
        assertThatThrownBy(() -> service.create(CUSTOMER, request("INSTANT", "AUTOMATIC", SELECTED_HELPER, null)))
                .isInstanceOfSatisfying(ApiException.class,
                        error -> assertThat(error.getCode()).isEqualTo("SELECTED_HELPER_NOT_ALLOWED"));
    }

    private static BookingQuoteService service(JdbcTemplate jdbc, DirectBookingEligibility eligibility,
            DynamicPricingEngine pricing, CustomerCatalogRepository catalog, ObjectMapper json,
            Environment environment) {
        return new BookingQuoteService(jdbc, json, environment, pricing, new DynamicFieldValidation(), catalog,
                new DynamicBookingClock(Clock.fixed(NOW, ZoneOffset.UTC)), mock(PromotionalDiscounts.class), eligibility);
    }

    private static MockEnvironment environment() {
        return new MockEnvironment().withProperty("dynamic.booking.quote-policy-approved", "true")
                .withProperty("dynamic.booking.quote-ttl", "PT15M");
    }

    private static BookingQuoteService.Request request(String bookingMode, String assignmentMode,
            Long selectedHelperId, Instant scheduledAt) {
        ObjectMapper json = new ObjectMapper().registerModule(new com.fasterxml.jackson.datatype.jsr310.JavaTimeModule());
        JsonNode draft = json.createObjectNode().put("categoryId", 3).put("taskId", 11)
                .put("schemaVersion", 1).put("durationHours", 1).set("fieldValues", json.createObjectNode());
        return new BookingQuoteService.Request(draft, bookingMode, "12 Test Road", LATITUDE, LONGITUDE,
                scheduledAt, null, assignmentMode, selectedHelperId);
    }

    private static final class QuoteJdbc extends JdbcTemplate {
        private final boolean hasPublished;
        private String savedContext;
        private Object savedConfigurationId;
        private Object savedRevisionId;
        private Object savedPricingSource;

        private QuoteJdbc() { this(true); }
        private QuoteJdbc(boolean hasPublished) { this.hasPublished = hasPublished; }

        @Override
        public <T> List<T> queryForList(String sql, Class<T> elementType, Object... args) {
            if (sql.contains("FROM users WHERE id=? AND role='CUSTOMER'")) {
                return List.of(elementType.cast(CUSTOMER));
            }
            throw new AssertionError("Unexpected typed SQL in quote unit test: " + sql);
        }

        @Override
        public List<Map<String, Object>> queryForList(String sql, Object... args) {
            if (sql.contains("SELECT s.id AS configuration_id")) {
                return hasPublished ? List.of(Map.of("configuration_id", 19L, "id", 21L, "schema_version", 1,
                        "supports_instant", true, "supports_scheduled", true, "definition", "{\"fields\":[]}", "pricing_model", "HOURLY"))
                        : List.of();
            }
            if (sql.contains("SELECT id,effective_from FROM category_rates")) return List.of();
            throw new AssertionError("Unexpected SQL in quote unit test: " + sql);
        }

        @Override
        public int update(String sql, Object... args) {
            if (sql.contains("INSERT INTO dynamic_booking_quotes")) {
                savedConfigurationId = args[2];
                savedRevisionId = args[3];
                savedPricingSource = args[4];
                savedContext = (String) args[7];
                return 1;
            }
            throw new AssertionError("Unexpected update in quote unit test: " + sql);
        }
    }
}
