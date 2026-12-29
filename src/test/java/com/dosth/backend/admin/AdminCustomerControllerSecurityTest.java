package com.dosth.backend.admin;

import com.dosth.backend.Controller.AdminCustomerController;
import com.dosth.backend.dto.AdminCustomerPageResponse;
import com.dosth.backend.service.AdminCustomerService;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Instant;
import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import com.dosth.backend.common.exception.GlobalExceptionHandler;
import com.dosth.backend.config.SecurityConfig;

@WebMvcTest(AdminCustomerController.class)
@AutoConfigureMockMvc
@Import({SecurityConfig.class, GlobalExceptionHandler.class})
class AdminCustomerControllerSecurityTest {

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private AdminCustomerService adminCustomerService;

    @MockitoBean
    private JwtDecoder jwtDecoder;

    @BeforeEach
    void setUp() {
        when(adminCustomerService.listCustomers(
                eq(0), eq(20), eq(null), eq(null), eq(null), eq(null), eq("createdAt"), eq("DESC")
        )).thenReturn(new AdminCustomerPageResponse(List.of(), 0, 20, 0, 0, true, true));
        when(jwtDecoder.decode("admin-token")).thenReturn(token("ADMIN"));
        when(jwtDecoder.decode("customer-token")).thenReturn(token("CUSTOMER"));
        when(jwtDecoder.decode("helper-token")).thenReturn(token("HELPER"));
    }

    @Test
    void rejectsUnauthenticatedRequests() throws Exception {
        mockMvc.perform(get("/api/v1/admin/customers"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void rejectsCustomerAndHelperRoles() throws Exception {
        mockMvc.perform(get("/api/v1/admin/customers")
                        .header("Authorization", "Bearer customer-token"))
                .andExpect(status().isForbidden());

        mockMvc.perform(get("/api/v1/admin/customers")
                        .header("Authorization", "Bearer helper-token"))
                .andExpect(status().isForbidden());
    }

    @Test
    void allowsAdminRoleToReachCustomerListing() throws Exception {
        mockMvc.perform(get("/api/v1/admin/customers")
                        .header("Authorization", "Bearer admin-token"))
                .andExpect(status().isOk());

        verify(adminCustomerService).listCustomers(
                0, 20, null, null, null, null, "createdAt", "DESC"
        );
    }

    @Test
    void allowsAdminRoleToRequestBlockedCustomers() throws Exception {
        mockMvc.perform(get("/api/v1/admin/customers")
                        .queryParam("status", "BLOCKED")
                        .header("Authorization", "Bearer admin-token"))
                .andExpect(status().isOk());

        verify(adminCustomerService).listCustomers(
                0, 20, null, "BLOCKED", null, null, "createdAt", "DESC"
        );
    }

    @Test
    void rejectsInvalidPaginationParameters() throws Exception {
        mockMvc.perform(get("/api/v1/admin/customers")
                        .queryParam("size", "101")
                        .header("Authorization", "Bearer admin-token"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void customerProfileEditEndpointIsRemovedWhileReadRemainsAvailable() throws Exception {
        mockMvc.perform(get("/api/v1/admin/customers/42")
                        .header("Authorization", "Bearer admin-token"))
                .andExpect(status().isOk());

        mockMvc.perform(patch("/api/v1/admin/customers/42")
                        .header("Authorization", "Bearer admin-token")
                        .contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                        .content("{\"fullName\":\"Blocked Edit\"}"))
                .andExpect(status().isMethodNotAllowed());

        verify(adminCustomerService, never()).updateCustomer(any(), any(), any());
    }

    private Jwt token(String role) {
        Instant now = Instant.now();
        return Jwt.withTokenValue(role.toLowerCase() + "-token")
                .header("alg", "none")
                .subject("1")
                .claim("roles", List.of(role))
                .issuedAt(now)
                .expiresAt(now.plusSeconds(900))
                .build();
    }
}
