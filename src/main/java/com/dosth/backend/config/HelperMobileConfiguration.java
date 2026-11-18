package com.dosth.backend.config;

import com.dosth.backend.dto.ApiError;
import com.dosth.backend.service.HelperEarningsAccess;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Clock;
import java.time.Instant;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.http.MediaType;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationConverter;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.authorization.AuthorizationDecision;

@Configuration
@EnableConfigurationProperties({HelperMobileProperties.class, HelperWorkflowProperties.class})
public class HelperMobileConfiguration {
    @Bean("helperMobileClock")
    public Clock helperMobileClock() {
        return Clock.systemUTC();
    }

    /** Only the new Helper surfaces are matched; existing auth/Admin/KYC chains are unchanged. */
    @Bean
    @Order(1)
    @ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
    public SecurityFilterChain helperMobileSecurity(HttpSecurity http,
            JwtAuthenticationConverter converter, ObjectMapper json, HelperEarningsAccess earningsAccess) throws Exception {
        http.securityMatcher("/api/v1/helpers/me/profile", "/api/v1/helpers/me/dashboard",
                        "/api/v1/helpers/me/earnings", "/api/v1/helpers/me/reviews", "/api/v1/helpers/availability", "/api/v1/helpers/location")
                .csrf(AbstractHttpConfigurer::disable)
                .formLogin(AbstractHttpConfigurer::disable)
                .httpBasic(AbstractHttpConfigurer::disable)
                .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(a -> a
                        .requestMatchers("/api/v1/helpers/me/earnings").access((authentication, context) ->
                                new AuthorizationDecision(earningsAccess.allowed(authentication.get())))
                        .anyRequest().hasRole("HELPER"))
                .exceptionHandling(e -> e
                        .authenticationEntryPoint((request, response, error) -> {
                            response.setStatus(401);
                            response.setContentType(MediaType.APPLICATION_JSON_VALUE);
                            json.writeValue(response.getOutputStream(), new ApiError(Instant.now(), 401,
                                    "AUTHENTICATION_FAILED", "An access token is required", request.getRequestURI()));
                        })
                        .accessDeniedHandler((request, response, error) -> {
                            response.setStatus(403);
                            response.setContentType(MediaType.APPLICATION_JSON_VALUE);
                            json.writeValue(response.getOutputStream(), new ApiError(Instant.now(), 403,
                                    "FORBIDDEN", "Helper access is required", request.getRequestURI()));
                        }))
                .oauth2ResourceServer(o -> o.jwt(j -> j.jwtAuthenticationConverter(converter)));
        return http.build();
    }
}
