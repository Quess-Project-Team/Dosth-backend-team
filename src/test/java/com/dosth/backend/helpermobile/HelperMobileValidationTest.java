package com.dosth.backend.helpermobile;

import com.dosth.backend.config.HelperMobileProperties;
import com.dosth.backend.dto.HelperMobileDtos.*;
import com.dosth.backend.dto.HelperWorkflowDtos.Start;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.validation.Validation;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class HelperMobileValidationTest {
    private final ObjectMapper json = new ObjectMapper();

    @Test void readModelsRejectMissingOrUnsafeDatabaseUrlsBeforeContextStartup(){
        String isolated="jdbc:postgresql://127.0.0.1:5432/dosth_helper_mobile_test_ci";
        assertThat(HelperReadModelTestSupport.requireTestDatabaseUrl(isolated)).isEqualTo(isolated);
        for(String url:new String[]{null,"","jdbc:postgresql://127.0.0.1:5432/dosth","jdbc:postgresql://localhost:5432/dosth",
                isolated+"?currentSchema=public","jdbc:postgresql://127.0.0.1:5432/postgres"})
            assertThatThrownBy(()->HelperReadModelTestSupport.requireTestDatabaseUrl(url)).isInstanceOf(IllegalStateException.class);
    }

    @Test void readModelGuardRejectsDevelopmentDatabaseIdentityWithoutOpeningAConnection(){
        var support=new HelperReadModelTestSupport(){};
        support.jdbc=mock(org.springframework.jdbc.core.JdbcTemplate.class);
        when(support.jdbc.queryForObject("SELECT current_database()",String.class)).thenReturn("dosth");
        assertThatThrownBy(support::guard).isInstanceOf(AssertionError.class);
    }

    @Test void jobStartRequiresExactlySixAsciiDigitsAndPreservesLeadingZeros() throws Exception {
        try(var factory=Validation.buildDefaultValidatorFactory()){
            var validator=factory.getValidator();
            var leadingZero=json.readValue("{\"code\":\"000042\"}",Start.class);
            assertThat(leadingZero.code()).isEqualTo("000042");
            assertThat(validator.validate(leadingZero)).isEmpty();
            assertThat(validator.validate(new Start("123456"))).isEmpty();
            assertThat(validator.validate(new Start(null))).isNotEmpty();
            for(String code:new String[]{""," ","12345","1234567"," 123456","123456 ","12 456","12345a","12345\n","\uFF11\uFF12\uFF13\uFF14\uFF15\uFF16","\u0661\u0662\u0663\u0664\u0665\u0666","+12345","123.45"})
                assertThat(validator.validate(new Start(code))).isNotEmpty();
        }
    }

    @Test void jobStartRejectsMissingAndNonStringJsonCodes(){
        for(String body:new String[]{"{}","[]","{\"code\":null}","{\"code\":123456}","{\"code\":true}","{\"code\":[]}","{\"code\":{}}"})
            assertThatThrownBy(()->json.readValue(body,Start.class)).isInstanceOf(Exception.class);
    }

    @Test void profileUpdatesCannotMassAssignProtectedOrUnknownFieldsOrFullName() {
        for (String body : new String[]{"{}", "[]", "{\"nickname\":null}",
                "{\"full_name\":\"New Name\"}",
                "{\"nickname\":\"Shiva\",\"full_name\":\"New Name\"}",
                "{\"nickname\":\"Shiva\",\"approval_status\":\"APPROVED\"}",
                "{\"nickname\":\"Shiva\",\"photo_object_key\":\"private\"}",
                "{\"nickname\":\"Line\\nBreak\"}"}) {
            assertThatThrownBy(() -> json.readValue(body, ProfileUpdate.class)).isInstanceOf(Exception.class);
        }
    }

    @Test void nicknameValidationAcceptsAlphabeticWordsSeparatedBySingleSpacesAndRejectsInvalidValues() throws Exception {
        try (var factory = Validation.buildDefaultValidatorFactory()) {
            var validator = factory.getValidator();
            for (String valid : new String[]{"Shiva", "SivaChowdary", "SHIVA", "Shiva Chowdary", "Shiva Kumar Chowdary"}) {
                ProfileUpdate parsed = json.readValue("{\"nickname\":\"" + valid + "\"}", ProfileUpdate.class);
                assertThat(parsed.nickname()).isEqualTo(valid);
                assertThat(validator.validate(parsed)).isEmpty();
            }
            // Leading/trailing whitespace is trimmed before validation
            ProfileUpdate trimmedSingle = json.readValue("{\"nickname\":\"  Shiva  \"}", ProfileUpdate.class);
            assertThat(trimmedSingle.nickname()).isEqualTo("Shiva");
            assertThat(validator.validate(trimmedSingle)).isEmpty();
            ProfileUpdate trimmedMulti = json.readValue("{\"nickname\":\"  Shiva Chowdary  \"}", ProfileUpdate.class);
            assertThat(trimmedMulti.nickname()).isEqualTo("Shiva Chowdary");
            assertThat(validator.validate(trimmedMulti)).isEmpty();

            // Exactly 50 characters is accepted
            String fiftyChars = "a".repeat(24) + " " + "b".repeat(25);
            ProfileUpdate parsedFifty = json.readValue("{\"nickname\":\"" + fiftyChars + "\"}", ProfileUpdate.class);
            assertThat(parsedFifty.nickname()).isEqualTo(fiftyChars);
            assertThat(validator.validate(parsedFifty)).isEmpty();

            for (String invalid : new String[]{"", "  ", "shiva123", "Shiva@123", "Shiva  Kumar",
                    "Shiva   Kumar Chowdary", "Shiva_Dev", "12345", "x".repeat(51)}) {
                assertThatThrownBy(() -> json.readValue("{\"nickname\":\"" + invalid + "\"}", ProfileUpdate.class))
                        .isInstanceOf(Exception.class);
                assertThat(validator.validate(new ProfileUpdate(invalid))).isNotEmpty();
            }
            // Direct Bean Validation rejects untrimmed leading/trailing spaces
            assertThat(validator.validate(new ProfileUpdate(" Shiva"))).isNotEmpty();
            assertThat(validator.validate(new ProfileUpdate("Shiva "))).isNotEmpty();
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
