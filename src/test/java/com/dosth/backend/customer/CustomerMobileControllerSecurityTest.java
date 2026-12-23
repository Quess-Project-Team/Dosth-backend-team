package com.dosth.backend.customer;

import com.dosth.backend.Controller.*;
import com.dosth.backend.common.exception.GlobalExceptionHandler;
import com.dosth.backend.config.SecurityConfig;
import com.dosth.backend.dto.CustomerMobileDtos.*;
import com.dosth.backend.dto.CustomerMobileDtos.CustomerPageResponse;
import com.dosth.backend.service.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest({
        CustomerProfileController.class,
        CustomerAddressController.class,
        CustomerCatalogController.class,
        CustomerLocationController.class,
        CustomerBookingController.class,
        CustomerBookingLifecycleController.class,
        CustomerHelperDiscoveryController.class,
        CustomerEligibleHelpersController.class,
        CustomerNotificationController.class,
        CustomerDeviceController.class
})
@AutoConfigureMockMvc
@Import({SecurityConfig.class, GlobalExceptionHandler.class})
class CustomerMobileControllerSecurityTest {

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private CustomerProfileService profileService;

    @MockitoBean
    private CustomerAddressService addressService;

    @MockitoBean
    private CustomerCatalogService catalogService;

    @MockitoBean
    private CustomerLocationService locationService;

    @MockitoBean
    private CustomerBookingService bookingService;

    @MockitoBean
    private CustomerHelperDiscoveryService discoveryService;

    @MockitoBean
    private CustomerEligibleHelpersService eligibleHelpersService;

    @MockitoBean
    private CustomerNotificationService notificationService;

    @MockitoBean
    private JwtDecoder jwtDecoder;

    @BeforeEach
    void setUp() {
        when(jwtDecoder.decode("customer-token")).thenReturn(token("CUSTOMER", "101"));
        when(jwtDecoder.decode("helper-token")).thenReturn(token("HELPER", "202"));
        when(jwtDecoder.decode("admin-token")).thenReturn(token("ADMIN", "1"));
    }

    @Test
    void publicEndpointsAccessibleWithoutAuth() throws Exception {
        when(catalogService.listCategories()).thenReturn(List.of());
        mockMvc.perform(get("/api/v1/categories"))
                .andExpect(status().isOk());

        when(locationService.validateLocation(any())).thenReturn(
                new LocationValidationResponse(true, "ZONE_METRO_DEFAULT", "OK", new BigDecimal("12.97"), new BigDecimal("77.59"))
        );
        mockMvc.perform(post("/api/v1/locations/validate")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"latitude\":12.9716,\"longitude\":77.5946}"))
                .andExpect(status().isOk());
    }

    @Test
    void publicHelperDiscoveryEndpointsAccessibleWithoutAuth() throws Exception {
        PublicHelperResponse helper = new PublicHelperResponse(
                201L, "Sunil Kumar",
                "/api/v1/public/helpers/201/profile-picture?v=0123456789abcdef",
                "0123456789abcdef",
                new BigDecimal("4.85"), 24, new BigDecimal("95.50"),
                List.of("Cleaning")
        );
        when(discoveryService.getHelperProfile(201L)).thenReturn(helper);
        mockMvc.perform(get("/api/v1/helpers/201"))
                .andExpect(status().isOk());

        when(discoveryService.getHelperReviews(201L)).thenReturn(List.of());
        mockMvc.perform(get("/api/v1/helpers/201/reviews"))
                .andExpect(status().isOk());
    }

    @Test
    void nonNumericHelperRouteDoesNotMatchDiscoveryController() throws Exception {
        mockMvc.perform(get("/api/v1/helpers/events"))
                .andExpect(status().isNotFound());
    }

    @Test
    void customerProfileRejectsUnauthenticated() throws Exception {
        mockMvc.perform(get("/api/v1/customers/me"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void customerProfileRejectsHelperRole() throws Exception {
        mockMvc.perform(get("/api/v1/customers/me")
                        .header("Authorization", "Bearer helper-token"))
                .andExpect(status().isForbidden());
    }

    @Test
    void eligibleHelperDiscoveryRequiresCustomerAuthentication() throws Exception {
        String path = "/api/v1/customers/me/eligible-helpers?categoryId=1&taskId=2&latitude=20&longitude=85";
        mockMvc.perform(get(path)).andExpect(status().isUnauthorized());
        mockMvc.perform(get(path).header("Authorization", "Bearer helper-token"))
                .andExpect(status().isForbidden());
    }

    @Test
    void eligibleHelperDiscoveryServesCustomerWithoutCaching() throws Exception {
        when(eligibleHelpersService.list(eq(101L), eq(1L), eq(2L), any(BigDecimal.class), any(BigDecimal.class), eq(0), eq(20)))
                .thenReturn(new CustomerPageResponse<>(List.of(), 0, 20, 0, 0, true, true));
        mockMvc.perform(get("/api/v1/customers/me/eligible-helpers?categoryId=1&taskId=2&latitude=20&longitude=85")
                        .header("Authorization", "Bearer customer-token"))
                .andExpect(status().isOk())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.header()
                        .string("Cache-Control", "no-store"));
    }

    @Test
    void customerProfileAllowsCustomerRole() throws Exception {
        when(profileService.getProfile(101L)).thenReturn(
                new CustomerProfileResponse(101L, "Ravi", "+910000000001", "ravi@example.com", OffsetDateTime.now())
        );

        mockMvc.perform(get("/api/v1/customers/me")
                        .header("Authorization", "Bearer customer-token"))
                .andExpect(status().isOk());
    }

    @Test
    void savedAddressesAllowCustomerRole() throws Exception {
        when(addressService.listAddresses(101L)).thenReturn(List.of());

        mockMvc.perform(get("/api/v1/me/addresses")
                        .header("Authorization", "Bearer customer-token"))
                .andExpect(status().isOk());
    }

    @Test
    void savedAddressesRejectHelperRole() throws Exception {
        mockMvc.perform(get("/api/v1/me/addresses")
                        .header("Authorization", "Bearer helper-token"))
                .andExpect(status().isForbidden());
    }

    private Jwt token(String role, String subject) {
        Instant now = Instant.now();
        return Jwt.withTokenValue(role.toLowerCase() + "-token")
                .header("alg", "none")
                .subject(subject)
                .claim("roles", List.of(role))
                .issuedAt(now)
                .expiresAt(now.plusSeconds(900))
                .build();
    }
}
