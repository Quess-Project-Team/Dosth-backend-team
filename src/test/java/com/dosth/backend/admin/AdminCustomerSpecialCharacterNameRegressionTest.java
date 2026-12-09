package com.dosth.backend.admin;

import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Bug_033 exercises the production validator supplied by the stacked Bug_032 branch. */
class AdminCustomerSpecialCharacterNameRegressionTest extends AdminCustomerNameApiTestSupport {
    @ParameterizedTest(name = "Bug_033 rejects symbol, punctuation or blank input [{index}]")
    @ValueSource(strings = {"@#$%", "!@#$%^&*", "---", "...", "😀", "😀😀", " ", "", "\u00a0",
            "\u0301\u0308", "Omm😀", "Omm@Parida", "Omm/Parida", "Omm\tParida", "Omm\nParida", "\u200d"})
    void invalidNamesCannotReachRepositoriesOrSuccessAudit(String name) throws Exception {
        assertRejectedName(name);
    }

    @ParameterizedTest
    @ValueSource(strings = {"Anne-Marie", "O'Connor", "D’Arcy", "Anne‐Marie", "Anne‑Marie", "Jean·Luc",
            "A. P. Rao", "ସ୍ନେହାଶିଷ", "Jose\u0301 Álvarez"})
    void approvedPunctuationAndCombiningMarksRemainValid(String name) throws Exception {
        adminPatch(Map.of("fullName", name)).andExpect(status().isOk())
                .andExpect(jsonPath("$.fullName").value(name));
        assertThat(profile.getFullName()).isEqualTo(name);
    }

    @Test
    void existingMaximumLengthIsStillAccepted() throws Exception {
        String name = "A".repeat(149) + ".";
        adminPatch(Map.of("fullName", name)).andExpect(status().isOk())
                .andExpect(jsonPath("$.fullName").value(name));
    }

    @Test
    void overlongNamesAreRejectedByTheExistingDtoBeforeMutation() throws Exception {
        assertRejectedName("A".repeat(151));
    }

    @ParameterizedTest
    @MethodSource("unauthorizedCallers")
    void nameValidationDoesNotReplaceAuthenticationOrAuthorization(String bearer, int expected) throws Exception {
        patchAs("{\"fullName\":\"@#$%\"}", bearer).andExpect(status().is(expected));
        assertOriginalState();
        verifyNoInteractions(users, profiles, auditJdbc);
    }

    static Stream<Arguments> unauthorizedCallers() {
        return Stream.of(Arguments.of(null, 401), Arguments.of("customer-token", 403), Arguments.of("helper-token", 403));
    }

    @Test
    void contactOnlyPatchDoesNotRevalidateAnUntouchedLegacyName() throws Exception {
        profile.changeFullName("12345");
        adminPatch(Map.of("email", "changed@example.invalid")).andExpect(status().isOk())
                .andExpect(jsonPath("$.fullName").value("12345"));
        assertThat(profile.getFullName()).isEqualTo("12345");
    }

    @Test
    void explicitNullNameAloneRetainsTheExistingEmptyPatchError() throws Exception {
        patchAs("{\"fullName\":null}", "admin-token").andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("REQUEST_FAILED"))
                .andExpect(jsonPath("$.message").value("At least one field must be provided"));
        assertOriginalState();
        verifyNoInteractions(users, profiles, auditJdbc);
    }

    @Test
    void invalidNameErrorsDoNotEchoTheSubmittedValue() throws Exception {
        String name = "Sensitive@Name";
        var result = adminPatch(Map.of("fullName", name)).andExpect(status().isBadRequest()).andReturn();
        var body = json.readTree(result.getResponse().getContentAsByteArray());
        assertThat(body.path("message").asText()).doesNotContain(name);
        assertThat(body.path("fieldErrors").get(0).path("message").asText()).doesNotContain(name);
        assertOriginalState();
        verifyNoInteractions(users, profiles, auditJdbc);
    }
}
