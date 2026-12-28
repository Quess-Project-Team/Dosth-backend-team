package com.dosth.backend.config;

import com.dosth.backend.security.AdminSessionValidationFilter;
import com.dosth.backend.service.HelperEarningsAccess;
import java.time.Clock;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationConverter;
import org.springframework.security.oauth2.server.resource.web.authentication.BearerTokenAuthenticationFilter;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.authorization.AuthorizationDecision;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;

@Configuration
@EnableConfigurationProperties({HelperMobileProperties.class, HelperWorkflowProperties.class,
        ScheduledFulfilmentProperties.class})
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
            JwtAuthenticationConverter converter,HelperApiSecurity errors,
            UrlBasedCorsConfigurationSource corsConfigurationSource) throws Exception {
        http.securityMatcher("/api/v1/helpers/me/profile", "/api/v1/helpers/me/dashboard",
                        "/api/v1/helpers/me/categories",
                        "/api/v1/helpers/me/earnings", "/api/v1/helpers/me/reviews", "/api/v1/helpers/availability", "/api/v1/helpers/location")
                .cors(cors -> cors.configurationSource(corsConfigurationSource))
                .csrf(AbstractHttpConfigurer::disable)
                .formLogin(AbstractHttpConfigurer::disable)
                .httpBasic(AbstractHttpConfigurer::disable)
                .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(a -> a
                        .anyRequest().hasRole("HELPER"))
                .exceptionHandling(e->e.authenticationEntryPoint(errors).accessDeniedHandler(errors))
                .oauth2ResourceServer(o -> o.authenticationEntryPoint(errors).accessDeniedHandler(errors).jwt(j -> j.jwtAuthenticationConverter(converter)));
        return http.build();
    }

    /** Preserve canonical Bill access for Customer/Admin and add current-account checks for Helpers. */
    @Bean @Order(3)
    @ConditionalOnWebApplication(type=ConditionalOnWebApplication.Type.SERVLET)
    public SecurityFilterChain helperBillSecurity(HttpSecurity http,JwtAuthenticationConverter converter,HelperEarningsAccess access,HelperApiSecurity errors,
            UrlBasedCorsConfigurationSource corsConfigurationSource,
            ObjectProvider<AdminSessionValidationFilter> adminSessionValidationFilterProvider)throws Exception{
        http.securityMatcher("/api/v1/bookings/{id}/bill").csrf(AbstractHttpConfigurer::disable).formLogin(AbstractHttpConfigurer::disable).httpBasic(AbstractHttpConfigurer::disable)
            .cors(cors -> cors.configurationSource(corsConfigurationSource))
            .sessionManagement(s->s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
            .authorizeHttpRequests(a->a.anyRequest().access((authentication,context)->{
                var auth=authentication.get();boolean helper=auth.getAuthorities().stream().anyMatch(x->x.getAuthority().equals("ROLE_HELPER"));
                boolean other=auth.getAuthorities().stream().anyMatch(x->x.getAuthority().equals("ROLE_CUSTOMER")||x.getAuthority().equals("ROLE_ADMIN"));
                return new AuthorizationDecision(helper?access.allowed(auth):other);
            })).exceptionHandling(e->e.authenticationEntryPoint(errors).accessDeniedHandler(errors))
            .oauth2ResourceServer(o->o.authenticationEntryPoint(errors).accessDeniedHandler(errors).jwt(j->j.jwtAuthenticationConverter(converter)));
        AdminSessionValidationFilter sessionValidationFilter =
                adminSessionValidationFilterProvider.getIfAvailable();
        if (sessionValidationFilter != null) {
            http.addFilterAfter(sessionValidationFilter, BearerTokenAuthenticationFilter.class);
        }
        return http.build();
    }
}
