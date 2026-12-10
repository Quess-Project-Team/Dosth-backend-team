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
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.BeanUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Real Admin HTTP/security/service path; repositories and audit JDBC cannot access a database. */
@WebMvcTest(controllers = AdminCustomerController.class, properties = {
        "spring.datasource.url=jdbc:postgresql://127.0.0.1:1/name_regression_no_database",
        "spring.flyway.enabled=false",
        "spring.data.redis.port=1",
        "spring.rabbitmq.port=1"
})
@Import({SecurityConfig.class, GlobalExceptionHandler.class, AdminCustomerService.class,
        AdminCustomerAuditRepository.class})
abstract class AdminCustomerNameApiTestSupport {
    protected static final long CUSTOMER_ID = 42L;
    protected static final String ORIGINAL_NAME = "Original Customer";
    protected static final String ORIGINAL_EMAIL = "original@example.invalid";
    protected static final String ORIGINAL_PHONE = "+919900000001";
    private static final OffsetDateTime ORIGINAL_UPDATED_AT = OffsetDateTime.parse("2026-01-02T03:04:05Z");

    @Autowired protected MockMvc mvc;
    @Autowired protected ObjectMapper json;
    @MockitoBean protected UserRepository users;
    @MockitoBean protected CustomerProfileRepository profiles;
    @MockitoBean protected JdbcTemplate auditJdbc;
    @MockitoBean protected JwtDecoder jwtDecoder;
    protected User customer;
    protected CustomerProfile profile;
    private OffsetDateTime originalProfileUpdatedAt;

    @BeforeEach
    void prepareCustomer() {
        customer = BeanUtils.instantiateClass(User.class);
        ReflectionTestUtils.setField(customer, "id", CUSTOMER_ID);
        ReflectionTestUtils.setField(customer, "role", UserRole.CUSTOMER);
        ReflectionTestUtils.setField(customer, "status", UserStatus.ACTIVE);
        ReflectionTestUtils.setField(customer, "phone", ORIGINAL_PHONE);
        ReflectionTestUtils.setField(customer, "createdAt", ORIGINAL_UPDATED_AT);
        ReflectionTestUtils.setField(customer, "updatedAt", ORIGINAL_UPDATED_AT);
        profile = new CustomerProfile(CUSTOMER_ID, ORIGINAL_NAME);
        profile.changeEmail(ORIGINAL_EMAIL);
        originalProfileUpdatedAt = profile.getUpdatedAt();
        when(users.findById(CUSTOMER_ID)).thenReturn(Optional.of(customer));
        when(profiles.findById(CUSTOMER_ID)).thenReturn(Optional.of(profile));
        for (String role : List.of("ADMIN", "CUSTOMER", "HELPER")) {
            when(jwtDecoder.decode(role.toLowerCase() + "-token")).thenReturn(token(role));
        }
    }

    protected ResultActions adminPatch(Map<String, ?> fields) throws Exception {
        return patchAs(json.writeValueAsString(fields), "admin-token");
    }

    protected ResultActions patchAs(String body, String bearer) throws Exception {
        var request = patch("/api/v1/admin/customers/{id}", CUSTOMER_ID)
                .contentType(MediaType.APPLICATION_JSON).content(body);
        if (bearer != null) request.header("Authorization", "Bearer " + bearer);
        return mvc.perform(request);
    }

    protected void assertRejectedName(String name) throws Exception {
        adminPatch(Map.of("fullName", name, "email", "changed@example.invalid", "phone", "9123456789"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"))
                .andExpect(jsonPath("$.fieldErrors[0].field").value("fullName"))
                .andExpect(jsonPath("$.fieldErrors[0].message").isNotEmpty());
        assertOriginalState();
        verifyNoInteractions(users, profiles, auditJdbc);
    }

    protected void assertOriginalState() {
        assertThat(profile.getFullName()).isEqualTo(ORIGINAL_NAME);
        assertThat(profile.getEmail()).isEqualTo(ORIGINAL_EMAIL);
        assertThat(profile.getUpdatedAt()).isEqualTo(originalProfileUpdatedAt);
        assertThat(customer.getPhone()).isEqualTo(ORIGINAL_PHONE);
        assertThat(customer.getUpdatedAt()).isEqualTo(ORIGINAL_UPDATED_AT);
    }

    private Jwt token(String role) {
        Instant now = Instant.now();
        return Jwt.withTokenValue(role.toLowerCase() + "-token")
                .header("alg", "none").subject("1").claim("roles", List.of(role))
                .issuedAt(now).expiresAt(now.plusSeconds(900)).build();
    }
}
