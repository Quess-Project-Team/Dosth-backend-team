package com.dosth.backend.security;

import com.dosth.backend.Controller.AdminAuthController;
import com.dosth.backend.Controller.CustomerAuthController;
import com.dosth.backend.Controller.HelperAuthController;
import com.dosth.backend.common.exception.GlobalExceptionHandler;
import com.dosth.backend.config.*;
import com.dosth.backend.dto.AdminLoginResponse;
import com.dosth.backend.service.*;
import jakarta.servlet.Filter;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.assertj.core.api.ThrowingConsumer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.http.HttpMessageConvertersAutoConfiguration;
import org.springframework.boot.autoconfigure.jackson.JacksonAutoConfiguration;
import org.springframework.boot.autoconfigure.security.oauth2.resource.servlet.OAuth2ResourceServerAutoConfiguration;
import org.springframework.boot.autoconfigure.security.servlet.SecurityAutoConfiguration;
import org.springframework.boot.autoconfigure.validation.ValidationAutoConfiguration;
import org.springframework.boot.autoconfigure.web.servlet.WebMvcAutoConfiguration;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.boot.test.context.runner.WebApplicationContextRunner;
import org.springframework.core.env.SystemEnvironmentPropertySource;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.*;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.hamcrest.Matchers.containsString;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** Real security chains and JWT cryptography; business services and schema guard use mocks, never a database. */
class RestCorsSecurityTest {
    private static final String ORIGIN = "https://frontend.example.test";
    private final WebApplicationContextRunner runner = new WebApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(WebMvcAutoConfiguration.class,
                    HttpMessageConvertersAutoConfiguration.class, JacksonAutoConfiguration.class,
                    ValidationAutoConfiguration.class, SecurityAutoConfiguration.class,
                    OAuth2ResourceServerAutoConfiguration.class))
            .withUserConfiguration(SecurityConfig.class, HelperMobileConfiguration.class,
                    HelperWorkflowConfiguration.class, HelperApiSecurity.class, JwtConfig.class,
                    GlobalExceptionHandler.class, AdminAuthController.class, CustomerAuthController.class,
                    HelperAuthController.class, ProtectedProbeController.class)
            .withPropertyValues("jwt.secret=AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=",
                    "jwt.issuer=dosth-backend", "jwt.audience=dosth-admin", "jwt.app-audience=dosth-app",
                    "helper.workflows.policy-approved=true", "helper.workflows.radius-meters=5000",
                    "helper.workflows.batch-size=10", "helper.workflows.max-attempts=3",
                    "helper.workflows.radius-expansion=2", "helper.workflows.offer-timeout=60s",
                    "helper.workflows.travel-buffer=15m", "helper.workflows.scheduled-lead-time=24h",
                    "helper.workflows.overtime-timeout=5m")
            .withBean(AdminAuthService.class, () -> mock(AdminAuthService.class))
            .withBean(CustomerAuthService.class, () -> mock(CustomerAuthService.class))
            .withBean(HelperAuthService.class, () -> mock(HelperAuthService.class))
            .withBean(LoginAttemptLimiter.class, () -> mock(LoginAttemptLimiter.class))
            .withBean(UserLoginAttemptLimiter.class, () -> mock(UserLoginAttemptLimiter.class))
            .withBean(AuthRateLimitService.class, () -> mock(AuthRateLimitService.class))
            .withBean(ClientIpResolver.class, ClientIpResolver::new)
            .withBean(HelperEarningsAccess.class, () -> {
                var access = mock(HelperEarningsAccess.class);
                when(access.allowed(any())).thenReturn(true);
                return access;
            })
            .withBean(JdbcTemplate.class, () -> {
                var jdbc = mock(JdbcTemplate.class);
                when(jdbc.queryForObject(anyString(), eq(Boolean.class))).thenReturn(true);
                return jdbc;
            });

    private void withMvc(boolean workflows, ThrowingConsumer<MockMvc> assertions) {
        runner.withPropertyValues("helper.workflows.enabled=" + workflows,
                        "dosth.cors.allowed-origins=" + ORIGIN + ",http://localhost:5173")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertions.accept(mvc(context));
                });
    }

    private static MockMvc mvc(org.springframework.web.context.WebApplicationContext context) {
        return MockMvcBuilders.webAppContextSetup(context)
                .addFilters(context.getBean("springSecurityFilterChain", Filter.class)).build();
    }

    @ParameterizedTest
    @CsvSource({"/api/v1/admin/customers,GET", "/api/v1/helpers/me/profile,PATCH",
            "/api/v1/helpers/availability,POST", "/api/v1/helpers/me/job-requests,GET",
            "/api/v1/bookings/42/accept,POST", "/api/v1/bookings/42/bill,GET",
            "/api/v1/helpers/me/kyc/documents/GOVERNMENT_ID_FRONT,PUT"})
    void approvedPreflightRunsBeforeAuthenticationAcrossAllFourChains(String path, String method) {
        withMvc(true, mvc -> mvc.perform(options(path).header("Origin", ORIGIN)
                        .header("Access-Control-Request-Method", method)
                        .header("Access-Control-Request-Headers", "authorization,content-type"))
                .andExpect(status().isOk()).andExpect(header().string("Access-Control-Allow-Origin", ORIGIN))
                .andExpect(header().string("Access-Control-Allow-Methods", containsString(method)))
                .andExpect(header().string("Access-Control-Allow-Headers", containsString("authorization")))
                .andExpect(header().string("Access-Control-Allow-Headers", containsString("content-type")))
                .andExpect(header().doesNotExist("Access-Control-Allow-Credentials")));
    }

    @ParameterizedTest
    @ValueSource(strings = {"/api/v1/bookings/42", "/api/v1/helpers/me/profile",
            "/api/v1/bookings/42/bill", "/api/v1/helpers/me/kyc"})
    void preflightAlsoWorksWhenHelperWorkflowsAreDisabled(String path) {
        withMvc(false, mvc -> mvc.perform(options(path).header("Origin", ORIGIN)
                        .header("Access-Control-Request-Method", "GET"))
                .andExpect(status().isOk()).andExpect(header().string("Access-Control-Allow-Origin", ORIGIN)));
    }

    @ParameterizedTest
    @ValueSource(strings = {"GET", "POST", "PUT", "PATCH", "DELETE", "OPTIONS"})
    void requiredMethodsAreAllowed(String method) {
        withMvc(true, mvc -> mvc.perform(options("/api/v1/bookings/42").header("Origin", ORIGIN)
                        .header("Access-Control-Request-Method", method))
                .andExpect(status().isOk()).andExpect(header().string("Access-Control-Allow-Methods", containsString(method))));
    }

    @ParameterizedTest
    @ValueSource(strings = {"https://unapproved.example.test", "null", "http://localhost:3000",
            "https://frontend.example.test.evil.test", "http://frontend.example.test", "https://frontend.example.test:444"})
    void unapprovedOriginsAreRejectedForPreflightAndActualRequests(String origin) {
        withMvc(true, mvc -> {
            mvc.perform(options("/api/v1/admin/auth/login").header("Origin", origin)
                            .header("Access-Control-Request-Method", "POST"))
                    .andExpect(status().isForbidden()).andExpect(header().doesNotExist("Access-Control-Allow-Origin"));
            mvc.perform(post("/api/v1/auth/customer/login").header("Origin", origin)
                            .contentType(MediaType.APPLICATION_JSON).content("{}"))
                    .andExpect(status().isForbidden()).andExpect(header().doesNotExist("Access-Control-Allow-Origin"));
        });
    }

    @Test
    void explicitLocalhostOriginWorksButUnapprovedMethodsAndHeadersAreRejected() {
        withMvc(true, mvc -> {
            mvc.perform(options("/api/v1/auth/customer/login").header("Origin", "http://localhost:5173")
                            .header("Access-Control-Request-Method", "POST"))
                    .andExpect(status().isOk()).andExpect(header().string("Access-Control-Allow-Origin", "http://localhost:5173"));
            mvc.perform(options("/api/v1/bookings/42").header("Origin", ORIGIN)
                            .header("Access-Control-Request-Method", "TRACE"))
                    .andExpect(status().isForbidden());
            mvc.perform(options("/api/v1/bookings/42").header("Origin", ORIGIN)
                            .header("Access-Control-Request-Method", "GET")
                            .header("Access-Control-Request-Headers", "X-Unapproved-Header"))
                    .andExpect(status().isForbidden());
        });
    }

    @Test
    void applicationYamlReadsEnvironmentAllowlistAndDefaultsToNoOrigins() {
        for (boolean configured : List.of(false, true)) {
            runner.withPropertyValues("helper.workflows.enabled=false").withInitializer(context -> {
                var sources = context.getEnvironment().getPropertySources();
                // Pin the variable in both cases so a developer's environment cannot change this test.
                sources.addFirst(new SystemEnvironmentPropertySource("cors-test-environment",
                        Map.of("DOSTH_CORS_ALLOWED_ORIGINS", configured ? ORIGIN : "")));
                try {
                    for (var source : new YamlPropertySourceLoader().load("application", new ClassPathResource("application.yml"))) {
                        sources.addLast(source);
                    }
                } catch (java.io.IOException error) {
                    throw new IllegalStateException(error);
                }
            }).run(context -> {
                assertThat(context).hasNotFailed();
                mvc(context).perform(options("/api/v1/admin/auth/login").header("Origin", ORIGIN)
                                .header("Access-Control-Request-Method", "POST"))
                        .andExpect(configured ? status().isOk() : status().isForbidden());
            });
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"*", "https://*.example.test", "null", "ftp://frontend.example.test",
            "https://user:password@frontend.example.test", "https://frontend.example.test/path",
            "https://frontend.example.test?query=1", "https://frontend.example.test#fragment",
            "https://frontend.example.test:0", "https://frontend.example.test:65536"})
    void unsafeOriginConfigurationFailsClosed(String origin) {
        assertThatThrownBy(() -> new SecurityConfig().corsConfigurationSource(origin))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("CORS origins must be exact HTTP(S) origins");
    }

    @ParameterizedTest
    @CsvSource({"/api/v1/admin/cors-probe,ADMIN,CUSTOMER", "/api/v1/customers/me,CUSTOMER,HELPER",
            "/api/v1/helpers/me/profile,HELPER,CUSTOMER", "/api/v1/bookings/42,CUSTOMER,ADMIN",
            "/api/v1/bookings/42/bill,CUSTOMER,OTHER"})
    void corsDoesNotBypassAuthenticationOrRoles(String path, String permittedRole, String wrongRole) {
        runner.withPropertyValues("helper.workflows.enabled=true", "dosth.cors.allowed-origins=" + ORIGIN)
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    var mvc = mvc(context);
                    mvc.perform(get(path).header("Origin", ORIGIN)).andExpect(status().isUnauthorized())
                            .andExpect(header().string("Access-Control-Allow-Origin", ORIGIN));
                    mvc.perform(get(path).header("Origin", ORIGIN).header("Authorization", "Bearer invalid.jwt"))
                            .andExpect(status().isUnauthorized()).andExpect(header().string("Access-Control-Allow-Origin", ORIGIN));
                    mvc.perform(get(path).header("Origin", ORIGIN).header("Authorization", "Bearer " + token(context, wrongRole, false)))
                            .andExpect(status().isForbidden());
                    String signedToken = token(context, permittedRole, false);
                    mvc.perform(get(path).header("Origin", ORIGIN).header("Authorization", "Bearer " + signedToken))
                            .andExpect(status().isOk()).andExpect(header().string("Access-Control-Allow-Origin", ORIGIN));
                    int signatureStart = signedToken.lastIndexOf('.') + 1;
                    String tamperedToken = signedToken.substring(0, signatureStart)
                            + (signedToken.charAt(signatureStart) == 'A' ? "B" : "A") + signedToken.substring(signatureStart + 1);
                    mvc.perform(get(path).header("Origin", ORIGIN).header("Authorization", "Bearer " + tamperedToken))
                            .andExpect(status().isUnauthorized());
                    mvc.perform(get(path).header("Origin", ORIGIN).header("Authorization", "Bearer " + token(context, permittedRole, true)))
                            .andExpect(status().isUnauthorized());
                    mvc.perform(get(path).header("Authorization", "Bearer " + signedToken))
                            .andExpect(status().isOk()).andExpect(header().doesNotExist("Access-Control-Allow-Origin"));
                });
    }

    @ParameterizedTest
    @ValueSource(strings = {"customer", "helper"})
    void customerAndHelperPublicRegistrationValidationAndLoginDenialRemainIntact(String role) {
        runner.withPropertyValues("helper.workflows.enabled=false", "dosth.cors.allowed-origins=" + ORIGIN)
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    var mvc = mvc(context);
                    if (role.equals("customer")) {
                        when(context.getBean(CustomerAuthService.class).login(any())).thenThrow(
                                new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Invalid username or password"));
                    } else {
                        when(context.getBean(HelperAuthService.class).login(any())).thenThrow(
                                new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Invalid username or password"));
                    }
                    mvc.perform(post("/api/v1/auth/" + role + "/register").header("Origin", ORIGIN)
                                    .contentType(MediaType.APPLICATION_JSON).content("{}"))
                            .andExpect(status().isBadRequest()).andExpect(header().string("Access-Control-Allow-Origin", ORIGIN));
                    String registration = "{\"username\":\"corsuser\",\"name\":\"Synthetic User\",\"phone\":\"9000000000\","
                            + "\"email\":\"cors@example.test\",\"password\":\"Synthetic1!\"}";
                    mvc.perform(post("/api/v1/auth/" + role + "/register").header("Origin", ORIGIN)
                                    .contentType(MediaType.APPLICATION_JSON).content(registration))
                            .andExpect(status().isCreated());
                    mvc.perform(post("/api/v1/auth/" + role + "/login").header("Origin", ORIGIN)
                                    .contentType(MediaType.APPLICATION_JSON).content("{\"username\":\"corsuser\",\"password\":\"invalid\"}"))
                            .andExpect(status().isUnauthorized()).andExpect(header().string("Access-Control-Allow-Origin", ORIGIN));
                    verify(context.getBean(UserLoginAttemptLimiter.class)).consume(eq(role + "-login"), eq("corsuser"), anyString());
                });
    }

    @Test
    void adminPasswordStepStillReturnsOnlyChallengeAndMfaFailureRemainsUnauthorized() {
        runner.withPropertyValues("helper.workflows.enabled=false", "dosth.cors.allowed-origins=" + ORIGIN)
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    var auth = context.getBean(AdminAuthService.class);
                    when(auth.login(any())).thenReturn(new AdminLoginResponse("synthetic-challenge", "TOTP_VERIFY", 300));
                    when(auth.verifyTotp(any())).thenThrow(new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Invalid authenticator code"));
                    var mvc = mvc(context);
                    mvc.perform(post("/api/v1/admin/auth/login").header("Origin", ORIGIN)
                                    .contentType(MediaType.APPLICATION_JSON).content("{\"username\":\"corsadmin\",\"password\":\"synthetic\"}"))
                            .andExpect(status().isOk()).andExpect(jsonPath("$.challenge").value("synthetic-challenge"))
                            .andExpect(jsonPath("$.nextStep").value("TOTP_VERIFY")).andExpect(jsonPath("$.accessToken").doesNotExist());
                    mvc.perform(post("/api/v1/admin/auth/totp/verify").header("Origin", ORIGIN)
                                    .contentType(MediaType.APPLICATION_JSON).content("{\"challenge\":\"synthetic-challenge\",\"code\":\"000000\"}"))
                            .andExpect(status().isUnauthorized()).andExpect(header().string("Access-Control-Allow-Origin", ORIGIN));
                    verify(context.getBean(LoginAttemptLimiter.class)).consume(eq("corsadmin"), anyString());
                    verify(auth).verifyTotp(any());
                });
    }

    @Test
    void multipartBearerRequestsWorkWithoutAllowingAnonymousUploads() {
        runner.withPropertyValues("helper.workflows.enabled=false", "dosth.cors.allowed-origins=" + ORIGIN)
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    var file = new MockMultipartFile("file", "synthetic.png", "image/png", new byte[]{1, 2, 3});
                    String path = "/api/v1/helpers/me/kyc/documents/GOVERNMENT_ID_FRONT";
                    mvc(context).perform(multipart(org.springframework.http.HttpMethod.PUT, path).file(file)
                                    .param("expected_version", "0").header("Origin", ORIGIN))
                            .andExpect(status().isUnauthorized());
                    mvc(context).perform(multipart(org.springframework.http.HttpMethod.PUT, path).file(file)
                                    .param("expected_version", "0").header("Origin", ORIGIN)
                                    .header("Authorization", "Bearer " + token(context, "HELPER", false)))
                            .andExpect(status().isOk()).andExpect(header().string("Access-Control-Allow-Origin", ORIGIN))
                            .andExpect(header().string("Access-Control-Expose-Headers", containsString("Content-Disposition")));
                });
    }

    @Test
    void nonCorsRequestsKeepExistingAuthorizationAndRestOriginsDoNotEnableWebSocketCors() {
        withMvc(true, mvc -> {
            mvc.perform(get("/api/v1/helpers/me/profile")).andExpect(status().isUnauthorized())
                    .andExpect(header().doesNotExist("Access-Control-Allow-Origin"));
            mvc.perform(options("/api/v1/helpers/events").header("Origin", ORIGIN)
                            .header("Access-Control-Request-Method", "GET"))
                    .andExpect(status().isForbidden()).andExpect(header().doesNotExist("Access-Control-Allow-Origin"));
        });
    }

    private static String token(org.springframework.context.ApplicationContext context, String role, boolean expired) {
        Instant now = Instant.now();
        var claims = JwtClaimsSet.builder().issuer("dosth-backend").subject("42")
                .audience(List.of("dosth-admin", "dosth-app")).claim("token_type", "access").claim("roles", List.of(role))
                .issuedAt(now.minusSeconds(600)).expiresAt(expired ? now.minusSeconds(120) : now.plusSeconds(300)).build();
        return context.getBean(JwtEncoder.class).encode(JwtEncoderParameters.from(
                JwsHeader.with(MacAlgorithm.HS256).build(), claims)).getTokenValue();
    }

    /** Only these protected response probes replace business controllers; public auth controllers above are real. */
    @RestController
    static class ProtectedProbeController {
        @GetMapping({"/api/v1/admin/cors-probe", "/api/v1/customers/me", "/api/v1/helpers/me/profile",
                "/api/v1/bookings/42", "/api/v1/bookings/42/bill"})
        public Map<String, String> read() { return Map.of("status", "synthetic-test-response"); }

        @PutMapping(value = "/api/v1/helpers/me/kyc/documents/GOVERNMENT_ID_FRONT", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
        public Map<String, String> upload(@RequestPart("file") org.springframework.web.multipart.MultipartFile file) {
            return Map.of("status", "synthetic-upload-probe");
        }
    }
}
