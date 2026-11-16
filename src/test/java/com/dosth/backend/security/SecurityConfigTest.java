package com.dosth.backend.security;

import com.dosth.backend.config.SecurityConfig;
import java.time.Instant;
import java.util.Collection;
import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.security.oauth2.resource.servlet.OAuth2ResourceServerAutoConfiguration;
import org.springframework.boot.autoconfigure.security.servlet.SecurityAutoConfiguration;
import org.springframework.boot.autoconfigure.web.servlet.WebMvcAutoConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.test.context.runner.WebApplicationContextRunner;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationConverter;
import org.springframework.security.web.SecurityFilterChain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

class SecurityConfigTest {

    private final SecurityConfig securityConfig = new SecurityConfig();

    @Test
    @DisplayName("1. JwtAuthenticationConverter maps 'roles' claim to 'ROLE_ADMIN' authority")
    void testJwtAuthenticationConverterRoleMapping() {
        JwtAuthenticationConverter converter = securityConfig.jwtAuthenticationConverter();

        Jwt jwt = Jwt.withTokenValue("mock-access-token")
                .header("alg", "HS256")
                .claim("sub", "1")
                .claim("iss", "dosth-backend")
                .claim("aud", List.of("dosth-admin"))
                .claim("token_type", "access")
                .claim("roles", List.of("ADMIN"))
                .issuedAt(Instant.now())
                .expiresAt(Instant.now().plusSeconds(900))
                .build();

        var authentication = converter.convert(jwt);

        assertThat(authentication).isNotNull();
        Collection<? extends GrantedAuthority> authorities = authentication.getAuthorities();
        assertThat(authorities)
                .extracting(GrantedAuthority::getAuthority)
                .containsExactly("ROLE_ADMIN");
    }

    @Test
    @DisplayName("2. JwtAuthenticationConverter handles single string role gracefully")
    void testJwtAuthenticationConverterSingleStringRole() {
        JwtAuthenticationConverter converter = securityConfig.jwtAuthenticationConverter();

        Jwt jwt = Jwt.withTokenValue("mock-access-token")
                .header("alg", "HS256")
                .claim("sub", "1")
                .claim("token_type", "access")
                .claim("roles", "ADMIN")
                .issuedAt(Instant.now())
                .expiresAt(Instant.now().plusSeconds(900))
                .build();

        var authentication = converter.convert(jwt);

        assertThat(authentication).isNotNull();
        assertThat(authentication.getAuthorities())
                .extracting(GrantedAuthority::getAuthority)
                .containsExactly("ROLE_ADMIN");
    }

    @Test
    @DisplayName("3. SecurityFilterChain bean is not created in non-web application context")
    void testSecurityFilterChainNotCreatedInNonWebContext() {
        new ApplicationContextRunner()
                .withUserConfiguration(SecurityConfig.class)
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).doesNotHaveBean(SecurityFilterChain.class);
                    assertThat(context).hasSingleBean(JwtAuthenticationConverter.class);
                });
    }

    @Test
    @DisplayName("4. SecurityFilterChain bean is created in servlet web application context")
    void testSecurityFilterChainCreatedInServletWebContext() {
        new WebApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(
                        WebMvcAutoConfiguration.class,
                        SecurityAutoConfiguration.class,
                        OAuth2ResourceServerAutoConfiguration.class
                ))
                .withUserConfiguration(SecurityConfig.class)
                .withBean(JwtDecoder.class, () -> mock(JwtDecoder.class))
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).hasSingleBean(SecurityFilterChain.class);
                });
    }
}
