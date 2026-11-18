package com.dosth.backend.helpermobile;

import com.dosth.backend.config.HelperMobileProperties;
import com.dosth.backend.dto.HelperMobileDtos.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.validation.Validation;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;

class HelperMobileValidationTest {
    private final ObjectMapper json = new ObjectMapper();

    @Test void profileUpdatesCannotMassAssignProtectedOrUnknownFields() {
        for (String body : new String[]{"{}", "[]", "{\"full_name\":null}",
                "{\"full_name\":\"Allowed\",\"approval_status\":\"APPROVED\"}",
                "{\"full_name\":\"Allowed\",\"photo_object_key\":\"private\"}",
                "{\"full_name\":\"Line\\nBreak\"}"}) {
            assertThatThrownBy(() -> json.readValue(body, ProfileUpdate.class)).isInstanceOf(Exception.class);
        }
    }

    @Test void displayNameValidationRejectsBlankAndOverlongNames() throws Exception {
        try (var factory = Validation.buildDefaultValidatorFactory()) {
            var validator = factory.getValidator();
            assertThat(validator.validate(json.readValue("{\"full_name\":\"  \"}", ProfileUpdate.class))).isNotEmpty();
            assertThat(validator.validate(new ProfileUpdate("x".repeat(151)))).isNotEmpty();
            assertThat(validator.validate(json.readValue("{\"full_name\":\" Valid Name \"}", ProfileUpdate.class))).isEmpty();
        }
    }

    @Test void availabilityRequiresAnActualBooleanAndRejectsHelperIdentityInput() {
        for (String body : new String[]{"{}", "{\"online\":\"true\"}", "{\"online\":1}",
                "{\"online\":true,\"helper_id\":2}"}) {
            assertThatThrownBy(() -> json.readValue(body, AvailabilityRequest.class)).isInstanceOf(Exception.class);
        }
    }

    @Test void locationRequiresFiniteNumbersAccuracyAndAnOffsetTimestamp() {
        for (String body : new String[]{
                "{\"latitude\":\"20\",\"longitude\":85,\"accuracy_meters\":5,\"captured_at\":\"2026-11-18T10:00:00Z\"}",
                "{\"latitude\":20,\"longitude\":85,\"captured_at\":\"2026-11-18T10:00:00Z\"}",
                "{\"latitude\":20,\"longitude\":85,\"accuracy_meters\":5,\"captured_at\":\"2026-11-18T10:00:00\"}"}) {
            assertThatThrownBy(() -> json.readValue(body, LocationRequest.class)).isInstanceOf(Exception.class);
        }
    }

    @Test void operationalSettingsRejectUnsafeExpiryAndForeignRedisNamespaces() {
        assertThatThrownBy(() -> new HelperMobileProperties(Duration.ZERO, Duration.ofSeconds(60),
                Duration.ofSeconds(30), "dosth:helper-mobile:")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new HelperMobileProperties(Duration.ofSeconds(120), Duration.ofSeconds(20),
                Duration.ofSeconds(30), "dosth:helper-mobile:")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new HelperMobileProperties(Duration.ofSeconds(120), Duration.ofSeconds(60),
                Duration.ofSeconds(30), "admin-login:")).isInstanceOf(IllegalArgumentException.class);
    }
}
