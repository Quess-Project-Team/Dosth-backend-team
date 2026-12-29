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
    @ParameterizedTest
    @ValueSource(strings = {
            "{\"fullName\":\"12345\"}",
            "{\"fullName\":\"  Omm   Snehasish Parida  \"}",
            "{\"email\":\"changed@example.invalid\"}",
            "{\"phone\":\"9123456789\"}"})
    void adminCustomerProfilePatchEndpointIsRemovedBeforeAnyCustomerOrAuditInteraction(String payload) throws Exception {
        patchAs(payload, "admin-token").andExpect(status().isMethodNotAllowed());
        assertOriginalState();
        verify(profiles, never()).save(any());
        verify(profiles, never()).flush();
        verify(users, never()).save(any());
        verifyNoInteractions(auditJdbc);
    }
}
