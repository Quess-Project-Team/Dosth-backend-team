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
