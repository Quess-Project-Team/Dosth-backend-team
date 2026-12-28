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
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * HTTP/security regression coverage confirming Admin Customer profile PATCH is removed
 * while preserving unauthenticated (401) and non-admin (403) security checks.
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
    @ValueSource(strings = {
            "{\"phone\":\"9123456789\"}",
            "{\"fullName\":\"Changed Customer\",\"email\":\"changed@example.invalid\",\"phone\":\"+919876543210\"}",
            "{}"
    })
    void adminPhoneAndProfilePatchIsRemovedWithoutPersistenceOrAudit(String payload) throws Exception {
        mvc.perform(adminPatch(payload))
                .andExpect(status().isMethodNotAllowed());

        assertOriginalState();
        verifyNoInteractions(users, profiles, auditJdbc);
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

    private Jwt token(String role) {
        Instant now = Instant.now();
        return Jwt.withTokenValue(role.toLowerCase() + "-token")
                .header("alg", "none").subject("1").claim("roles", List.of(role))
                .issuedAt(now).expiresAt(now.plusSeconds(900)).build();
    }
}
