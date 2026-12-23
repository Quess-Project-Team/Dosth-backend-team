package com.dosth.backend.dynamic;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import java.time.Instant;
import org.junit.jupiter.api.Test;

class BookingConfirmationResultTest {
    private final ObjectMapper json = new ObjectMapper().registerModule(new JavaTimeModule());

    @Test
    void directConfirmationResponsePreservesSelectedHelperForClientRecovery() throws Exception {
        var response = new BookingConfirmationService.Result(91, "SEARCHING", "quote-id",
                Instant.parse("2026-12-23T10:00:00Z"), "DIRECT", 42L);
        var payload = json.readTree(json.writeValueAsString(response));

        assertThat(payload.path("bookingId").asLong()).isEqualTo(91);
        assertThat(payload.path("assignmentMode").asText()).isEqualTo("DIRECT");
        assertThat(payload.path("selectedHelperId").asLong()).isEqualTo(42);
    }

    @Test
    void legacyConfirmationResultConstructorRemainsAutomaticAndCompatible() {
        var response = new BookingConfirmationService.Result(91, "SEARCHING", "quote-id",
                Instant.parse("2026-12-23T10:00:00Z"));

        assertThat(response.assignmentMode()).isEqualTo("AUTOMATIC");
        assertThat(response.selectedHelperId()).isNull();
    }
}
