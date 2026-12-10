package com.dosth.backend.admin;

import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class AdminCustomerNumericNameRegressionTest extends AdminCustomerNameApiTestSupport {
    @ParameterizedTest(name = "Bug_032 rejects numeric customer name [{index}]")
    @ValueSource(strings = {"12345", "1234567890", "00000", "१२३४५", "١٢٣٤٥", "１２３４５",
            "ⅫⅧ", "²³", "Omm123", "123Omm", "Omm 123", "Omm१२३"})
    void rejectsNumericNamesBeforeAnyCustomerOrAuditInteraction(String name) throws Exception {
        assertRejectedName(name);
    }

    @ParameterizedTest
    @MethodSource("approvedNames")
    void preservesApprovedUnicodeNamesAndNormalizesOnlySpaces(String input, String expected) throws Exception {
        adminPatch(Map.of("fullName", input))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.fullName").value(expected))
                .andExpect(jsonPath("$.email").value(ORIGINAL_EMAIL))
                .andExpect(jsonPath("$.phone").value(ORIGINAL_PHONE));
        assertThat(profile.getFullName()).isEqualTo(expected);
        verify(profiles).save(profile);
        verify(profiles).flush();
        verify(users, never()).save(any());
        verify(auditJdbc).update(contains("INSERT INTO audit_logs"), eq(1L),
                eq("ADMIN_CUSTOMER_PROFILE_UPDATED"), eq(CUSTOMER_ID), anyString());
    }

    static Stream<Arguments> approvedNames() {
        return Stream.of(
                Arguments.of("  Omm   Snehasish Parida  ", "Omm Snehasish Parida"),
                Arguments.of("ସ୍ନେହାଶିଷ", "ସ୍ନେହାଶିଷ"),
                Arguments.of("Jose\u0301 Alvarez", "Jose\u0301 Alvarez"),
                Arguments.of("अनन्या शर्मा", "अनन्या शर्मा"),
                Arguments.of("محمد علي", "محمد علي"),
                Arguments.of("李 小龍", "李 小龍"),
                Arguments.of("\uD801\uDC00 Name", "\uD801\uDC00 Name"),
                Arguments.of("José\u00a0  Álvarez", "José Álvarez"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"{\"email\":\"changed@example.invalid\"}",
            "{\"fullName\":null,\"email\":\"changed@example.invalid\"}",
            "{\"phone\":\"9123456789\"}",
            "{\"fullName\":null,\"phone\":\"9123456789\"}"})
    void omittedOrNullNamePreservesExistingNameForContactOnlyUpdates(String payload) throws Exception {
        patchAs(payload, "admin-token").andExpect(status().isOk())
                .andExpect(jsonPath("$.fullName").value(ORIGINAL_NAME));
        assertThat(profile.getFullName()).isEqualTo(ORIGINAL_NAME);
    }

    @Test
    void normalizedEquivalentNameIsANoOpWithoutWritesOrAudit() throws Exception {
        adminPatch(Map.of("fullName", "  Original   Customer  ")).andExpect(status().isOk());
        assertOriginalState();
        verify(profiles, never()).save(any());
        verify(profiles, never()).flush();
        verify(users, never()).save(any());
        verifyNoInteractions(auditJdbc);
    }
}
