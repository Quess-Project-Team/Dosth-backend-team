package com.dosth.backend.catalog;

import com.dosth.backend.dynamic.DynamicBookingDetails;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class DynamicBookingDetailsTest {

    private final ObjectMapper json = new ObjectMapper();

    private final DynamicBookingDetails details =
        new DynamicBookingDetails(null, json);

    @Test
    void legacyBookingPreservesNullMetadata() {
        assertThat(details.parse(null)).isNull();
    }

    @Test
    void historicalMetadataExcludesInternalConfiguration() {
        var result = details.parse("""
            {
              "pricingModel": "PACKAGE",
              "bookingDraft": {"packageId": "deep"},
              "configurationSnapshot": {
                "currency": "INR",
                "internalSecret": "private",
                "priceMinor": 99999,
                "fields": [{
                  "id": "rooms",
                  "label": "Rooms",
                  "type": "SELECT",
                  "internalRule": "private",
                  "options": [{
                    "value": "two",
                    "label": "Two rooms",
                    "internalCost": 500
                  }]
                }],
                "packages": [
                  {
                    "id": "deep",
                    "name": "Deep clean",
                    "active": true,
                    "priceMinor": 99999,
                    "internalMargin": 100
                  },
                  {
                    "id": "other",
                    "name": "Other package",
                    "priceMinor": 50000
                  }
                ]
              },
              "breakdown": {"totalMinor": 99999}
            }
            """);

        var config = result.path("configurationSnapshot");

        assertThat(config.path("currency").asText())
            .isEqualTo("INR");

        assertThat(config.has("internalSecret")).isFalse();
        assertThat(config.has("priceMinor")).isFalse();

        var field = config.path("fields").get(0);

        assertThat(field.path("id").asText())
            .isEqualTo("rooms");

        assertThat(field.has("internalRule")).isFalse();

        var option = field.path("options").get(0);

        assertThat(option.path("label").asText())
            .isEqualTo("Two rooms");

        assertThat(option.has("internalCost")).isFalse();

        assertThat(config.path("packages").size())
            .isEqualTo(1);

        var selected = config.path("packages").get(0);

        assertThat(selected.path("id").asText())
            .isEqualTo("deep");

        assertThat(selected.has("priceMinor")).isFalse();
        assertThat(selected.has("internalMargin")).isFalse();

        assertThat(result.path("breakdown")
            .path("totalMinor").asLong())
            .isEqualTo(99999L);
    }
}