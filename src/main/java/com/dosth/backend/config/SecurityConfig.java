package com.dosth.backend.config;

import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationConverter;
import org.springframework.security.oauth2.server.resource.authentication.JwtGrantedAuthoritiesConverter;
import org.springframework.security.web.SecurityFilterChain;

@Configuration
public class SecurityConfig {

    @Bean
    @ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
    public SecurityFilterChain securityFilterChain(HttpSecurity http) throws Exception {

        http
            .csrf(AbstractHttpConfigurer::disable)
            .formLogin(AbstractHttpConfigurer::disable)
            .httpBasic(AbstractHttpConfigurer::disable)

            .sessionManagement(session ->
                session.sessionCreationPolicy(SessionCreationPolicy.STATELESS)
            )

            .authorizeHttpRequests(auth -> auth

                // Customer and Helper phone OTP authentication (reserved for a possible later phone+OTP login; no controller yet)
                .requestMatchers(
                    "/api/v1/auth/otp/request",
                    "/api/v1/auth/otp/verify"
                ).permitAll()

                // Customer and Helper public endpoints
                .requestMatchers(
                    HttpMethod.POST,
                    "/api/v1/auth/customer/register",
                    "/api/v1/auth/customer/login",
                    "/api/v1/auth/helper/register",
                    "/api/v1/auth/helper/login",
                    "/api/v1/auth/refresh",
                    "/api/v1/auth/logout",
                    "/api/v1/payments/webhook"
                ).permitAll()

                // Customer and Helper authenticated endpoints
                .requestMatchers("/api/v1/auth/me").hasAnyRole("CUSTOMER", "HELPER")
                .requestMatchers("/api/v1/payments/order", "/api/v1/payments/verify").hasRole("CUSTOMER")
                .requestMatchers("/api/v1/bookings/*/bill").hasAnyRole("CUSTOMER", "HELPER", "ADMIN")
                .requestMatchers("/api/v1/helpers/me/earnings").hasRole("HELPER")

                // Admin profile endpoint
                .requestMatchers(HttpMethod.GET, "/api/v1/admin/auth/me").hasRole("ADMIN")

                // Public catalog and discovery (explicit paths; /api/v1/helpers/events is excluded –
                // it is a WebSocket endpoint owned by HelperWorkflowConfiguration's security chain)
                .requestMatchers(
                    HttpMethod.GET,
                    "/api/v1/categories",
                    "/api/v1/categories/**",
                    "/api/v1/helpers",
                    "/api/v1/helpers/{id}",
                    "/api/v1/helpers/{id}/reviews"
                ).permitAll()
                .requestMatchers(
                    HttpMethod.POST,
                    "/api/v1/locations/validate"
                ).permitAll()

                // Customer mobile authenticated endpoints
                .requestMatchers(
                    "/api/v1/customers/**",
                    "/api/v1/me/**",
                    "/api/v1/notifications",
                    "/api/v1/bookings",
                    "/api/v1/bookings/**"
                ).hasAnyRole("CUSTOMER", "ADMIN")

                // Admin authentication: first and second factors, refresh, logout and recovery
                .requestMatchers(
                    "/api/v1/admin/auth/login",
                    "/api/v1/admin/auth/totp/verify",
                    "/api/v1/admin/auth/totp/enroll",
                    "/api/v1/admin/auth/totp/enroll/verify",
                    "/api/v1/admin/auth/refresh",
                    "/api/v1/admin/auth/logout",
                    "/api/v1/admin/auth/recovery/verify"
                ).permitAll()

                .requestMatchers("/actuator/health").permitAll()

                .requestMatchers("/api/v1/helpers/me/kyc", "/api/v1/helpers/me/kyc/**").hasRole("HELPER")

                // Admin-only access
                .requestMatchers("/api/v1/admin/**").hasRole("ADMIN")

                .anyRequest().authenticated()
            )

            .oauth2ResourceServer(oauth2 ->
                oauth2.jwt(jwt ->
                    jwt.jwtAuthenticationConverter(jwtAuthenticationConverter())
                )
            );

        return http.build();
    }

    @Bean
    public JwtAuthenticationConverter jwtAuthenticationConverter() {
        JwtGrantedAuthoritiesConverter grantedAuthoritiesConverter =
                new JwtGrantedAuthoritiesConverter();
        grantedAuthoritiesConverter.setAuthoritiesClaimName("roles");
        grantedAuthoritiesConverter.setAuthorityPrefix("ROLE_");

        JwtAuthenticationConverter jwtAuthenticationConverter =
                new JwtAuthenticationConverter();
        jwtAuthenticationConverter.setJwtGrantedAuthoritiesConverter(
                grantedAuthoritiesConverter
        );
        return jwtAuthenticationConverter;
    }
}
