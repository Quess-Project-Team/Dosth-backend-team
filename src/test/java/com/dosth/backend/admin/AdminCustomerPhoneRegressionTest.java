package com.dosth.backend.admin;

import com.dosth.backend.Controller.AdminCustomerController;
import com.dosth.backend.common.exception.GlobalExceptionHandler;
import com.dosth.backend.config.SecurityConfig;
import com.dosth.backend.entity.CustomerProfile;
import com.dosth.backend.entity.User;
import com.dosth.backend.entity.UserRole;
import com.dosth.backend.entity.UserStatus;
import com.dosth.backend.repository.AdminCustomerAuditRepository;
import com.dosth.backend.repository.CustomerProfileRepository;
import com.dosth.backend.repository.UserRepository;
import com.dosth.backend.service.AdminCustomerService;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.BeanUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * HTTP/security regression coverage using the real controller, service, normalizer and audit writer.
 * Persistence is mocked: these assertions do not establish PostgreSQL rollback behavior.
 */
@WebMvcTest(controllers = AdminCustomerController.class, properties = {
        "spring.datasource.url=jdbc:postgresql://127.0.0.1:1/phone_regression_no_database",
        "spring.flyway.enabled=false",
        "spring.data.redis.host=127.0.0.1",
        "spring.data.redis.port=1",
        "spring.rabbitmq.host=127.0.0.1",
        "spring.rabbitmq.port=1"
})
@Import({SecurityConfig.class, GlobalExceptionHandler.class, AdminCustomerService.class, AdminCustomerAuditRepository.class})
class AdminCustomerPhoneRegressionTest {

    private static final long CUSTOMER_ID = 42L;
    private static final String ORIGINAL_PHONE = "+919900000001";
    private static final String ORIGINAL_NAME = "Original Customer";
    private static final String ORIGINAL_EMAIL = "original@example.invalid";
    private static final OffsetDateTime ORIGINAL_UPDATED_AT = OffsetDateTime.parse("2026-01-02T03:04:05Z");

    @Autowired private MockMvc mvc;
    @Autowired private ObjectMapper json;
    @MockitoBean private UserRepository users;
    @MockitoBean private CustomerProfileRepository profiles;
    @MockitoBean private JdbcTemplate auditJdbc;
    @MockitoBean private JwtDecoder jwtDecoder;

    private User customer;
    private CustomerProfile profile;
    private OffsetDateTime originalProfileUpdatedAt;

    @BeforeEach
    void setUp() {
        customer = BeanUtils.instantiateClass(User.class);
        ReflectionTestUtils.setField(customer, "id", CUSTOMER_ID);
        ReflectionTestUtils.setField(customer, "phone", ORIGINAL_PHONE);
        ReflectionTestUtils.setField(customer, "role", UserRole.CUSTOMER);
        ReflectionTestUtils.setField(customer, "status", UserStatus.ACTIVE);
        ReflectionTestUtils.setField(customer, "createdAt", ORIGINAL_UPDATED_AT);
        ReflectionTestUtils.setField(customer, "updatedAt", ORIGINAL_UPDATED_AT);
        profile = new CustomerProfile(CUSTOMER_ID, ORIGINAL_NAME);
        profile.changeEmail(ORIGINAL_EMAIL);
        originalProfileUpdatedAt = profile.getUpdatedAt();
        when(jwtDecoder.decode("admin-token")).thenReturn(token("ADMIN"));
        when(jwtDecoder.decode("customer-token")).thenReturn(token("CUSTOMER"));
        when(jwtDecoder.decode("helper-token")).thenReturn(token("HELPER"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"987654321", "98765432101", "abcdefghij", "98765abcde", "@#$%^&*123", "1234567890"})
    void invalidPhoneInCombinedUpdateRejectsEveryFieldBeforePersistenceOrAudit(String invalidPhone) throws Exception {
        mvc.perform(adminPatch(json.writeValueAsString(Map.of(
                        "fullName", "Changed Customer", "email", "changed@example.invalid", "phone", invalidPhone))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"))
                .andExpect(jsonPath("$.fieldErrors.length()").value(1))
                .andExpect(jsonPath("$.fieldErrors[0].field").value("phone"))
                .andExpect(jsonPath("$.fieldErrors[0].message").value("Invalid phone number format"));

        assertOriginalState();
        verifyNoInteractions(users, profiles, auditJdbc);
    }

    @ParameterizedTest
    @MethodSource("supportedPhones")
    void supportedPhoneRepresentationsUseCanonicalValueForResponseUniquenessAndSave(
            String input, String canonical) throws Exception {
        loadCustomer();

        mvc.perform(adminPatch(json.writeValueAsString(Map.of("phone", input))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.phone").value(canonical))
                .andExpect(jsonPath("$.fullName").value(ORIGINAL_NAME))
                .andExpect(jsonPath("$.email").value(ORIGINAL_EMAIL));

        assertThat(customer.getPhone()).isEqualTo(canonical);
        assertThat(profile.getFullName()).isEqualTo(ORIGINAL_NAME);
        assertThat(profile.getEmail()).isEqualTo(ORIGINAL_EMAIL);
        verify(users).existsByPhoneAndIdNot(canonical, CUSTOMER_ID);
        verify(users).save(customer);
        verify(users).flush();
        verifyProfileUpdateAudit();
    }

    static Stream<Arguments> supportedPhones() {
        return Stream.of(
                Arguments.of("6123456789", "+916123456789"),
                Arguments.of("7123456789", "+917123456789"),
                Arguments.of("8123456789", "+918123456789"),
                Arguments.of("9123456789", "+919123456789"),
                Arguments.of("+919876543210", "+919876543210"),
                Arguments.of("+14155552671", "+14155552671"),
                Arguments.of(" 98765-43210 ", "+919876543210"),
                Arguments.of("+1 415-555-2671", "+14155552671"),
                // Preserve the existing international syntax policy, including prefixed Indian input.
                Arguments.of("+911234567890", "+911234567890")
        );
    }

    @ParameterizedTest
    @ValueSource(strings = {"9900000001", "+919900000001", " 99000-00001 "})
    void equivalentNormalizedFieldsAreANoOpWithoutPersistenceOrSuccessAudit(String phone) throws Exception {
        loadCustomer();

        mvc.perform(adminPatch(json.writeValueAsString(Map.of(
                        "fullName", " " + ORIGINAL_NAME + " ", "email", " ORIGINAL@EXAMPLE.INVALID ", "phone", phone))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.phone").value(ORIGINAL_PHONE));

        assertOriginalState();
        verify(users, never()).existsByPhoneAndIdNot(any(), any());
        verifyNoPersistenceOrAudit();
    }

    @ParameterizedTest
    @ValueSource(strings = {"9123456789", "+91 91234-56789"})
    void canonicalDuplicateReturnsConflictWithoutPersistenceOrSuccessAudit(String input) throws Exception {
        loadCustomer();
        when(users.existsByPhoneAndIdNot("+919123456789", CUSTOMER_ID)).thenReturn(true);

        mvc.perform(adminPatch(json.writeValueAsString(Map.of("phone", input))))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("REQUEST_FAILED"))
                .andExpect(jsonPath("$.message").value("Phone number already exists"));

        assertOriginalState();
        verify(users).existsByPhoneAndIdNot("+919123456789", CUSTOMER_ID);
        verifyNoPersistenceOrAudit();
    }

    @ParameterizedTest
    @ValueSource(strings = {"{\"fullName\":\"Changed Customer\"}", "{\"fullName\":\"Changed Customer\",\"phone\":null}"})
    void omittedOrNullPhonePreservesPhoneWhileAnotherFieldUpdates(String payload) throws Exception {
        loadCustomer();

        mvc.perform(adminPatch(payload))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.fullName").value("Changed Customer"))
                .andExpect(jsonPath("$.phone").value(ORIGINAL_PHONE))
                .andExpect(jsonPath("$.email").value(ORIGINAL_EMAIL));

        assertThat(customer.getPhone()).isEqualTo(ORIGINAL_PHONE);
        verify(users, never()).existsByPhoneAndIdNot(any(), any());
        verify(users, never()).save(any());
        verify(users, never()).flush();
        verify(profiles).save(profile);
        verifyProfileUpdateAudit();
    }

    @ParameterizedTest
    @MethodSource("emptyUpdates")
    void emptyUpdatesRejectBeforeAnyStateChangePersistenceOrAudit(String payload, String message) throws Exception {
        mvc.perform(adminPatch(payload))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("REQUEST_FAILED"))
                .andExpect(jsonPath("$.message").value(message));

        assertOriginalState();
        verifyNoInteractions(users, profiles, auditJdbc);
    }

    static Stream<Arguments> emptyUpdates() {
        return Stream.of(
                Arguments.of("{}", "At least one field must be provided"),
                Arguments.of("{\"phone\":null}", "At least one field must be provided"),
                Arguments.of("{\"fullName\":\"Changed Customer\",\"phone\":\"\"}", "Phone number must not be blank"),
                Arguments.of("{\"email\":\"changed@example.invalid\",\"phone\":\"   \"}", "Phone number must not be blank")
        );
    }

    @ParameterizedTest
    @MethodSource("unauthorizedCallers")
    void unauthorizedPhoneUpdatesCannotReachPersistence(String bearer, int expectedStatus) throws Exception {
        var request = patch("/api/v1/admin/customers/{id}", CUSTOMER_ID)
                .contentType(MediaType.APPLICATION_JSON).content("{\"phone\":\"9123456789\"}");
        if (bearer != null) {
            request.header("Authorization", "Bearer " + bearer);
        }

        mvc.perform(request).andExpect(status().is(expectedStatus));

        assertOriginalState();
        verifyNoInteractions(users, profiles, auditJdbc);
    }

    static Stream<Arguments> unauthorizedCallers() {
        return Stream.of(Arguments.of(null, 401), Arguments.of("customer-token", 403), Arguments.of("helper-token", 403));
    }

    @Test
    void phoneUniqueConstraintRaceReturnsConflictWithoutSuccessfulAudit() throws Exception {
        loadCustomer();
        doThrow(new DataIntegrityViolationException(
                "duplicate key value violates unique constraint \"users_phone_key\""))
                .when(users).flush();

        mvc.perform(adminPatch("{\"phone\":\"9123456789\"}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("PHONE_ALREADY_REGISTERED"));

        verify(users).save(customer);
        verifyNoInteractions(auditJdbc);
        // The mocked flush proves error/audit handling only, not database transaction rollback.
    }

    private void loadCustomer() {
        when(users.findById(CUSTOMER_ID)).thenReturn(Optional.of(customer));
        when(profiles.findById(CUSTOMER_ID)).thenReturn(Optional.of(profile));
    }

    private MockHttpServletRequestBuilder adminPatch(String payload) {
        return patch("/api/v1/admin/customers/{id}", CUSTOMER_ID)
                .header("Authorization", "Bearer admin-token")
                .contentType(MediaType.APPLICATION_JSON).content(payload);
    }

    private void assertOriginalState() {
        assertThat(customer.getPhone()).isEqualTo(ORIGINAL_PHONE);
        assertThat(customer.getUpdatedAt()).isEqualTo(ORIGINAL_UPDATED_AT);
        assertThat(profile.getFullName()).isEqualTo(ORIGINAL_NAME);
        assertThat(profile.getEmail()).isEqualTo(ORIGINAL_EMAIL);
        assertThat(profile.getUpdatedAt()).isEqualTo(originalProfileUpdatedAt);
    }

    private void verifyNoPersistenceOrAudit() {
        verify(users, never()).save(any());
        verify(users, never()).flush();
        verify(profiles, never()).save(any());
        verify(profiles, never()).flush();
        verifyNoInteractions(auditJdbc);
    }

    private void verifyProfileUpdateAudit() {
        verify(auditJdbc).update(contains("INSERT INTO audit_logs"), eq(1L),
                eq("ADMIN_CUSTOMER_PROFILE_UPDATED"), eq(CUSTOMER_ID), anyString());
    }

    private Jwt token(String role) {
        Instant now = Instant.now();
        return Jwt.withTokenValue(role.toLowerCase() + "-token")
                .header("alg", "none").subject("1").claim("roles", List.of(role))
                .issuedAt(now).expiresAt(now.plusSeconds(900)).build();
    }
}
