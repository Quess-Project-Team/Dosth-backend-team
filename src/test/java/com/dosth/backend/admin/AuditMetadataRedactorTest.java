package com.dosth.backend.admin;

import static org.assertj.core.api.Assertions.assertThat;

import com.dosth.backend.service.AuditMetadataRedactor;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class AuditMetadataRedactorTest {

    private AuditMetadataRedactor redactor;
    private ObjectMapper objectMapper;

    @BeforeEach
    void setUp() {
        objectMapper = new ObjectMapper();
        redactor = new AuditMetadataRedactor(objectMapper);
    }

    @Test
    @DisplayName("Redacts sensitive keys regardless of case or depth")
    void redactsSensitiveKeysDeeply() throws Exception {
        String json = """
            {
                "user": "admin1",
                "PASSWORD": "plainPassword123",
                "nested": {
                    "apiKey": "xyz-12345",
                    "card_cvv": "123",
                    "totp_secret": "JBSWY3DPEHPK3PXP",
                    "session": {
                        "accessToken": "eyJhbGciOi...",
                        "safeField": "safeValue"
                    }
                },
                "items": [
                    {"password_hash": "bcrypt$hash", "description": "item1"},
                    {"safeKey": 123}
                ]
            }
            """;

        JsonNode root = objectMapper.readTree(json);
        JsonNode redacted = redactor.redact(root);

        assertThat(redacted.get("PASSWORD").asText()).isEqualTo("***");
        assertThat(redacted.get("nested").get("apiKey").asText()).isEqualTo("***");
        assertThat(redacted.get("nested").get("card_cvv").asText()).isEqualTo("***");
        assertThat(redacted.get("nested").get("totp_secret").asText()).isEqualTo("***");
        assertThat(redacted.get("nested").get("session").get("accessToken").asText()).isEqualTo("***");
        assertThat(redacted.get("nested").get("session").get("safeField").asText()).isEqualTo("safeValue");
        assertThat(redacted.get("items").get(0).get("password_hash").asText()).isEqualTo("***");
        assertThat(redacted.get("items").get(0).get("description").asText()).isEqualTo("item1");
    }

    @Test
    @DisplayName("Masks email and phone values")
    void masksEmailAndPhoneValues() {
        assertThat(redactor.maskEmail("anita.rao@example.com")).isEqualTo("an***ao@example.com");
        assertThat(redactor.maskPhone("+919876543210")).isEqualTo("+91******3210");
        assertThat(redactor.maskPhone("9876543210")).isEqualTo("98******10");
    }

    @Test
    @DisplayName("Caps string values at 500 characters")
    void capsStringValuesAt500() throws Exception {
        String longString = "A".repeat(600);
        String json = "{\"comment\": \"" + longString + "\"}";
        JsonNode redacted = redactor.redactJsonString(json);

        assertThat(redacted.get("comment").asText().length()).isEqualTo(500);
    }

    @Test
    @DisplayName("Handles oversized metadata payload exceeding 8 KB with truncated flag")
    void handlesOversizedPayload() throws Exception {
        StringBuilder sb = new StringBuilder("{");
        for (int i = 0; i < 200; i++) {
            sb.append("\"field").append(i).append("\": \"").append("val".repeat(30)).append("\"");
            if (i < 199) sb.append(",");
        }
        sb.append("}");

        JsonNode redacted = redactor.redactJsonString(sb.toString());
        assertThat(redacted.has("truncated")).isTrue();
        assertThat(redacted.get("truncated").asBoolean()).isTrue();
    }

    @Test
    @DisplayName("Parses non-JSON metadata under raw property with masking")
    void handlesNonJsonMetadata() {
        String raw = "User changed phone to +919876543210 and email test.user@dosth.com";
        JsonNode redacted = redactor.redactJsonString(raw);

        assertThat(redacted.has("raw")).isTrue();
        String rawText = redacted.get("raw").asText();
        assertThat(rawText).contains("+91******3210");
        assertThat(rawText).contains("te***er@dosth.com");
    }
}
