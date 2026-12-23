package com.dosth.backend.config;

import com.dosth.backend.security.AdminSessionValidationFilter;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.URI;
import java.util.Arrays;
import java.util.List;
import javax.sql.DataSource;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationConverter;
import org.springframework.security.oauth2.server.resource.authentication.JwtGrantedAuthoritiesConverter;
import org.springframework.security.oauth2.server.resource.web.authentication.BearerTokenAuthenticationFilter;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;

@Configuration
public class SecurityConfig {

    @Bean
    public UrlBasedCorsConfigurationSource corsConfigurationSource(
            @Value("${dosth.cors.allowed-origins:}") String configuredOrigins) {
        List<String> origins = Arrays.stream(configuredOrigins.split(","))
                .map(String::trim).filter(origin -> !origin.isEmpty())
                .map(SecurityConfig::validatedOrigin).distinct().toList();
        CorsConfiguration configuration = new CorsConfiguration();
        configuration.setAllowedOrigins(origins);
        configuration.setAllowedMethods(List.of("GET", "POST", "PUT", "PATCH", "DELETE", "OPTIONS"));
        configuration.setAllowedHeaders(List.of("Authorization", "Content-Type", "Accept", "If-None-Match"));
        configuration.setExposedHeaders(List.of("X-Request-ID", "X-Server-Time", "Retry-After", "Content-Disposition", "ETag"));
        configuration.setAllowCredentials(false);
        configuration.setMaxAge(600L);

        UrlBasedCorsConfigurationSource source = new UrlBasedCorsConfigurationSource();
        // REST origins must not relax the WebSocket endpoint's existing same-origin policy.
        source.registerCorsConfiguration("/api/v1/helpers/events", new CorsConfiguration());
        source.registerCorsConfiguration("/api/v1/**", configuration);
        return source;
    }

    private static String validatedOrigin(String origin) {
        URI uri;
        try {
            uri = URI.create(origin);
        } catch (IllegalArgumentException invalid) {
            throw new IllegalArgumentException("CORS origins must be exact HTTP(S) origins");
        }
        if (!("http".equalsIgnoreCase(uri.getScheme()) || "https".equalsIgnoreCase(uri.getScheme()))
                || uri.getHost() == null || origin.contains("*") || uri.getRawUserInfo() != null
                || uri.getRawQuery() != null || uri.getRawFragment() != null
                || !(uri.getRawPath().isEmpty() || "/".equals(uri.getRawPath()))
                || uri.getPort() < -1 || uri.getPort() == 0 || uri.getPort() > 65535) {
            throw new IllegalArgumentException("CORS origins must be exact HTTP(S) origins without wildcards, credentials or paths");
        }
        return origin.endsWith("/") ? origin.substring(0, origin.length() - 1) : origin;
    }

    @Bean
    public AdminSessionValidationFilter adminSessionValidationFilter(
            ObjectProvider<DataSource> dataSourceProvider,
            ObjectProvider<JdbcTemplate> jdbcTemplateProvider,
            ObjectProvider<ObjectMapper> objectMapperProvider,
            @Value("${jwt.audience:dosth-admin}") String adminAudience) {
        ObjectMapper objectMapper = objectMapperProvider.getIfAvailable(
                () -> new ObjectMapper().findAndRegisterModules()
        );
        SecurityErrorResponseWriter errorWriter = new SecurityErrorResponseWriter(objectMapper);
        JdbcTemplate jdbcTemplate = dataSourceProvider.getIfAvailable() != null
                ? jdbcTemplateProvider.getIfAvailable()
                : null;
        return new AdminSessionValidationFilter(
                jdbcTemplate,
                errorWriter,
                adminAudience
        );
    }

    @Bean
    public FilterRegistrationBean<AdminSessionValidationFilter> adminSessionValidationFilterRegistration(
            AdminSessionValidationFilter filter) {
        FilterRegistrationBean<AdminSessionValidationFilter> registration = new FilterRegistrationBean<>(filter);
        registration.setEnabled(false);
        return registration;
    }

    @Bean
    @ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
    public SecurityFilterChain securityFilterChain(HttpSecurity http,
            UrlBasedCorsConfigurationSource corsConfigurationSource,
            ObjectProvider<ObjectMapper> objectMapperProvider,
            ObjectProvider<AdminSessionValidationFilter> adminSessionValidationFilterProvider) throws Exception {

        ObjectMapper objectMapper = objectMapperProvider.getIfAvailable(
                () -> new ObjectMapper().findAndRegisterModules()
        );
        SecurityErrorResponseWriter errorWriter = new SecurityErrorResponseWriter(objectMapper);
        var entryPoint = SecurityErrorResponseWriter.entryPoint(errorWriter);
        var accessDeniedHandler = SecurityErrorResponseWriter.accessDeniedHandler(errorWriter, "Access denied");

        http
            .cors(cors -> cors.configurationSource(corsConfigurationSource))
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
                .requestMatchers("/api/v1/maps/**").hasAnyRole("CUSTOMER", "HELPER")
                .requestMatchers("/api/v1/payments/order", "/api/v1/payments/verify").hasRole("CUSTOMER")
                .requestMatchers("/api/v1/bookings/*/bill").hasAnyRole("CUSTOMER", "HELPER", "ADMIN")
                .requestMatchers(HttpMethod.GET, "/api/v1/bookings/*/disputes").hasAnyRole("CUSTOMER", "HELPER")
                .requestMatchers("/api/v1/helpers/me/earnings").hasRole("HELPER")

                // Admin profile & password change endpoints
                .requestMatchers("/api/v1/admin/auth/me/profile-picture").hasRole("ADMIN")
                .requestMatchers(HttpMethod.GET, "/api/v1/admin/auth/me").hasRole("ADMIN")
                .requestMatchers(HttpMethod.POST, "/api/v1/admin/auth/change-password").hasRole("ADMIN")

                // Catalog media is anonymous read-only; admin writes retain the ADMIN guard.
                .requestMatchers(HttpMethod.GET, "/api/v1/catalog-media/categories/*/image", "/api/v1/catalog-media/tasks/*/image").permitAll()
                .requestMatchers(HttpMethod.HEAD, "/api/v1/catalog-media/categories/*/image", "/api/v1/catalog-media/tasks/*/image").permitAll()
                .requestMatchers(HttpMethod.GET, "/api/v1/public/helpers/*/profile-picture").permitAll()
                .requestMatchers(HttpMethod.HEAD, "/api/v1/public/helpers/*/profile-picture").permitAll()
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
                .requestMatchers(
                    HttpMethod.GET,
                    "/api/v1/public/legal/**"
                ).permitAll()

                // Public promotional reads; all mutation and preview routes retain the Admin guard.
                .requestMatchers(HttpMethod.GET,"/api/v1/promotions/banners","/api/v1/promotions/banners/*/image").permitAll()
                .requestMatchers(HttpMethod.HEAD,"/api/v1/promotions/banners","/api/v1/promotions/banners/*/image").permitAll()

                // Customer mobile authenticated endpoints
                .requestMatchers("/api/v1/customers/me/profile-picture").hasRole("CUSTOMER")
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

                .requestMatchers("/api/v1/helpers/me/profile-picture").hasRole("HELPER")
                .requestMatchers("/api/v1/helpers/me/kyc", "/api/v1/helpers/me/kyc/**").hasRole("HELPER")

                // Admin-only access
                .requestMatchers("/api/v1/admin/**").hasRole("ADMIN")

                .anyRequest().authenticated()
            )

            .exceptionHandling(exception -> exception
                .authenticationEntryPoint(entryPoint)
                .accessDeniedHandler(accessDeniedHandler)
            )

            .oauth2ResourceServer(oauth2 ->
                oauth2
                    .authenticationEntryPoint(entryPoint)
                    .accessDeniedHandler(accessDeniedHandler)
                    .jwt(jwt ->
                        jwt.jwtAuthenticationConverter(jwtAuthenticationConverter())
                    )
            );

        AdminSessionValidationFilter sessionValidationFilter =
                adminSessionValidationFilterProvider.getIfAvailable();
        if (sessionValidationFilter != null) {
            http.addFilterAfter(sessionValidationFilter, BearerTokenAuthenticationFilter.class);
        }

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
