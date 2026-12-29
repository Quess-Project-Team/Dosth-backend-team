package com.dosth.backend.config;

import org.springframework.boot.autoconfigure.condition.*;
import org.springframework.boot.sql.init.dependency.DependsOnDatabaseInitialization;
import org.springframework.context.annotation.*;
import org.springframework.core.annotation.Order;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationConverter;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;

@Configuration
@ConditionalOnProperty(name="helper.workflows.enabled",havingValue="true")
public class HelperWorkflowConfiguration {
    @Bean @DependsOnDatabaseInitialization
    @ConditionalOnProperty(name="helper.workflows.lifecycle.enabled",havingValue="true")
    public Object helperLifecycleSchemaGuard(JdbcTemplate jdbc){
        if(!Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS(SELECT 1 FROM flyway_schema_history WHERE version='15' AND success)",Boolean.class)))throw new IllegalStateException("Assignment and OTP lifecycle requires coordinated V14 and V15 migrations");
        return new Object();
    }
    @Bean @DependsOnDatabaseInitialization
    @ConditionalOnProperty(name="helper.workflows.fanout.enabled",havingValue="true")
    public Object helperFanoutSchemaGuard(JdbcTemplate jdbc){
        if(!Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS(SELECT 1 FROM flyway_schema_history WHERE version='13' AND success)",Boolean.class)))
            throw new IllegalStateException("Round fan-out requires the coordinated V13 migration");
        return new Object();
    }
    @Bean @DependsOnDatabaseInitialization
    public Object helperWorkflowSchemaGuard(JdbcTemplate jdbc){
        Boolean ready=jdbc.queryForObject("""
            SELECT EXISTS(SELECT 1 FROM flyway_schema_history WHERE version='7' AND success)
            AND EXISTS(SELECT 1 FROM flyway_schema_history WHERE version='8' AND success)
            AND to_regclass('helper_job_offers') IS NOT NULL AND to_regclass('helper_booking_reservations') IS NOT NULL
            AND to_regclass('helper_notification_devices') IS NOT NULL
            """,Boolean.class);
        if(!Boolean.TRUE.equals(ready))throw new IllegalStateException("Helper workflows require coordinated, validated V7 and V8 migrations");
        return new Object();
    }
    @Bean @Order(2)
    @ConditionalOnWebApplication(type=ConditionalOnWebApplication.Type.SERVLET)
    public SecurityFilterChain helperWorkflowSecurity(HttpSecurity http,JwtAuthenticationConverter converter,HelperApiSecurity errors,
            UrlBasedCorsConfigurationSource corsConfigurationSource)throws Exception{
        // Exact scoped routes; the existing shared Bill and Payment security chains retain ownership.
        http.securityMatcher("/api/v1/helpers/me/job-requests","/api/v1/helpers/me/availability-windows","/api/v1/helpers/events",
            "/api/v1/bookings/{id}/reconfirmation",
            "/api/v1/bookings","/api/v1/bookings/{id}","/api/v1/bookings/{id}/accept","/api/v1/bookings/{id}/reject",
            "/api/v1/bookings/{id}/en-route","/api/v1/bookings/{id}/arrived","/api/v1/bookings/{id}/cancel","/api/v1/bookings/{id}/assignment-cancellations","/api/v1/bookings/{id}/support-termination-requests",
            "/api/v1/bookings/{id}/start","/api/v1/bookings/{id}/complete","/api/v1/bookings/{id}/overtime-requests",
            "/api/v1/bookings/{id}/rating","/api/v1/bookings/{id}/disputes","/api/v1/me/devices/{installationId}")
            .cors(cors -> cors.configurationSource(corsConfigurationSource))
            .csrf(AbstractHttpConfigurer::disable).formLogin(AbstractHttpConfigurer::disable).httpBasic(AbstractHttpConfigurer::disable)
            .sessionManagement(s->s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
            .authorizeHttpRequests(a->a
                .requestMatchers("/api/v1/helpers/**","/api/v1/bookings/{id}/accept","/api/v1/bookings/{id}/reject","/api/v1/bookings/{id}/reconfirmation",
                    "/api/v1/bookings/{id}/en-route","/api/v1/bookings/{id}/arrived","/api/v1/bookings/{id}/start",
                    "/api/v1/bookings/{id}/complete","/api/v1/bookings/{id}/overtime-requests").hasRole("HELPER")
                .anyRequest().hasAnyRole("HELPER","CUSTOMER"))
            .exceptionHandling(e->e.authenticationEntryPoint(errors).accessDeniedHandler(errors))
            .oauth2ResourceServer(o->o.authenticationEntryPoint(errors).accessDeniedHandler(errors).jwt(j->j.jwtAuthenticationConverter(converter)));
        return http.build();
    }
}
