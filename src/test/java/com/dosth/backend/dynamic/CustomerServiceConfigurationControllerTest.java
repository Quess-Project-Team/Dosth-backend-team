package com.dosth.backend.dynamic;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.dosth.backend.common.exception.ApiException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

class CustomerServiceConfigurationControllerTest {
    private final ObjectMapper json = new ObjectMapper();

    @Test
    void returns404WhenUnpublishedAndAssignmentModeOmittedOrAutomatic() {
        JdbcTemplate db = mock(JdbcTemplate.class);
        when(db.queryForList(anyString(), eq(20001L), eq(30001L))).thenReturn(List.of());
        DirectBookingFallbackPricing fallback = mock(DirectBookingFallbackPricing.class);
        CustomerServiceConfigurationController controller =
                new CustomerServiceConfigurationController(db, json, fallback);

        assertThatThrownBy(() -> controller.read(20001L, 30001L, null))
                .isInstanceOfSatisfying(ApiException.class,
                        e -> assertThat(e.getCode()).isEqualTo("SERVICE_CONFIGURATION_NOT_FOUND"));
        assertThatThrownBy(() -> controller.read(20001L, 30001L, "AUTOMATIC"))
                .isInstanceOfSatisfying(ApiException.class,
                        e -> assertThat(e.getCode()).isEqualTo("SERVICE_CONFIGURATION_NOT_FOUND"));
    }

    @Test
    void rejectsInvalidAssignmentMode() {
        JdbcTemplate db = mock(JdbcTemplate.class);
        CustomerServiceConfigurationController controller =
                new CustomerServiceConfigurationController(db, json, mock(DirectBookingFallbackPricing.class));

        assertThatThrownBy(() -> controller.read(20001L, 30001L, "EXPRESS"))
                .isInstanceOfSatisfying(ApiException.class,
                        e -> assertThat(e.getCode()).isEqualTo("INVALID_ASSIGNMENT_MODE"));
    }

    @Test
    void returnsCanonicalHourlyFallbackWhenAssignmentModeIsDirectAndUnpublished() {
        JdbcTemplate db = mock(JdbcTemplate.class);
        when(db.queryForList(anyString(), eq(20001L), eq(30001L))).thenReturn(List.of());
        DirectBookingFallbackPricing fallback = mock(DirectBookingFallbackPricing.class);
        ObjectNode def = json.createObjectNode().put("currency", "INR");
        def.putObject("duration").put("minimum", 1).put("maximum", 24).put("step", 0.5)
                .put("defaultValue", 1).put("unitLabel", "hours");
        def.putArray("fields");
        when(fallback.buildFallbackDefinition(eq(20001L), eq(30001L), any(Instant.class)))
                .thenReturn(Optional.of(def));

        CustomerServiceConfigurationController controller =
                new CustomerServiceConfigurationController(db, json, fallback);
        JsonNode result = controller.read(20001L, 30001L, "DIRECT");

        assertThat(result.path("schemaVersion").asInt()).isEqualTo(1);
        assertThat(result.path("categoryId").asLong()).isEqualTo(20001L);
        assertThat(result.path("taskId").asLong()).isEqualTo(30001L);
        assertThat(result.path("pricingModel").asText()).isEqualTo("HOURLY");
        assertThat(result.path("supportsInstant").asBoolean()).isTrue();
        assertThat(result.path("supportsScheduled").asBoolean()).isFalse();
        assertThat(result.path("fields").isArray()).isTrue();
        assertThat(result.path("fields")).isEmpty();
        assertThat(result.path("duration").path("minimum").asDouble()).isEqualTo(1.0);
        assertThat(result.has("configurationId")).isFalse();
        assertThat(result.has("revisionId")).isFalse();
    }

    @Test
    void preservesPublishedConfigurationEvenWhenInstantIsDisabled() {
        JdbcTemplate db = mock(JdbcTemplate.class);
        when(db.queryForList(anyString(), eq(20001L), eq(30001L))).thenReturn(List.of(Map.of(
                "schema_version", 1,
                "pricing_model", "FIXED",
                "supports_instant", false,
                "supports_scheduled", true,
                "definition", "{\"currency\":\"INR\",\"priceMinor\":50000,\"fields\":[]}")));
        DirectBookingFallbackPricing fallback = mock(DirectBookingFallbackPricing.class);

        CustomerServiceConfigurationController controller =
                new CustomerServiceConfigurationController(db, json, fallback);
        JsonNode result = controller.read(20001L, 30001L, "DIRECT");

        assertThat(result.path("pricingModel").asText()).isEqualTo("FIXED");
        assertThat(result.path("supportsInstant").asBoolean()).isFalse();
        assertThat(result.path("supportsScheduled").asBoolean()).isTrue();
    }
}
