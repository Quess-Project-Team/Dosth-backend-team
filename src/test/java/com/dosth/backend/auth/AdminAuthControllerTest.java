package com.dosth.backend.auth;

import com.dosth.backend.Controller.AdminAuthController;
import com.dosth.backend.dto.AdminLoginRequest;
import com.dosth.backend.dto.AdminLoginResponse;
import com.dosth.backend.dto.AdminLogoutRequest;
import com.dosth.backend.dto.AdminMessageResponse;
import com.dosth.backend.dto.AdminRecoveryCodeVerifyRequest;
import com.dosth.backend.dto.AdminRefreshTokenRequest;
import com.dosth.backend.dto.AdminTokenResponse;
import com.dosth.backend.dto.AdminTotpEnrollmentRequest;
import com.dosth.backend.dto.AdminTotpEnrollmentResponse;
import com.dosth.backend.dto.AdminTotpEnrollmentVerifyRequest;
import com.dosth.backend.dto.AdminTotpEnrollmentVerifyResponse;
import com.dosth.backend.dto.AdminTotpVerifyRequest;
import com.dosth.backend.service.AdminAuthService;
import com.dosth.backend.service.AuthRateLimitService;
import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import org.springframework.web.server.ResponseStatusException;

import com.dosth.backend.security.ClientIpResolver;
import com.dosth.backend.service.LoginAttemptLimiter;
import com.dosth.backend.security.LoginRateLimitExceededException;

@WebMvcTest(controllers = AdminAuthController.class)
@AutoConfigureMockMvc(addFilters = false)
class AdminAuthControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private AdminAuthService adminAuthService;

    @MockitoBean
    private LoginAttemptLimiter loginAttemptLimiter;

    @MockitoBean
    private AuthRateLimitService authRateLimitService;

    @MockitoBean
    private ClientIpResolver clientIpResolver;

    @BeforeEach
    void stubClientIp() {
        when(clientIpResolver.resolve(any())).thenReturn("127.0.0.1");
    }

    @Test
    @DisplayName("1. POST /refresh returns 200 with new tokens")
    void testRefreshEndpointSuccess() throws Exception {
        AdminTokenResponse tokenResponse = new AdminTokenResponse(
                "mock.access.jwt",
                "mock.refresh.token",
                "Bearer",
                900
        );
        when(adminAuthService.refreshToken(any(AdminRefreshTokenRequest.class)))
                .thenReturn(tokenResponse);

        mockMvc.perform(post("/api/v1/admin/auth/refresh")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"refreshToken\":\"sample-refresh-token\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.accessToken").value("mock.access.jwt"))
                .andExpect(jsonPath("$.refreshToken").value("mock.refresh.token"))
                .andExpect(jsonPath("$.tokenType").value("Bearer"))
                .andExpect(jsonPath("$.expiresIn").value(900));
    }

    @Test
    @DisplayName("2. POST /refresh with blank token returns 400 validation error")
    void testRefreshEndpointValidationError() throws Exception {
        mockMvc.perform(post("/api/v1/admin/auth/refresh")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"refreshToken\":\"\"}"))
                .andExpect(status().isBadRequest());
    }

    @Test
    @DisplayName("3. POST /refresh with invalid token returns 401")
    void testRefreshEndpointUnauthorized() throws Exception {
        when(adminAuthService.refreshToken(any(AdminRefreshTokenRequest.class)))
                .thenThrow(new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Invalid, expired or revoked refresh token"));

        mockMvc.perform(post("/api/v1/admin/auth/refresh")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"refreshToken\":\"invalid-token\"}"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    @DisplayName("4. POST /logout returns 200 with success message")
    void testLogoutEndpointSuccess() throws Exception {
        when(adminAuthService.logout(any(AdminLogoutRequest.class)))
                .thenReturn(new AdminMessageResponse("Logged out successfully"));

        mockMvc.perform(post("/api/v1/admin/auth/logout")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"refreshToken\":\"sample-refresh-token\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.message").value("Logged out successfully"));
    }

    @Test
    @DisplayName("5. POST /logout with blank token returns 400 validation error")
    void testLogoutEndpointValidationError() throws Exception {
        mockMvc.perform(post("/api/v1/admin/auth/logout")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"refreshToken\":\"\"}"))
                .andExpect(status().isBadRequest());
    }

    @Test
    @DisplayName("6. POST /totp/verify returns 200 with initial tokens")
    void testVerifyTotpEndpointSuccess() throws Exception {
        AdminTokenResponse tokenResponse = new AdminTokenResponse(
                "mock.access.jwt",
                "mock.refresh.token",
                "Bearer",
                900
        );
        when(adminAuthService.verifyTotp(any(AdminTotpVerifyRequest.class)))
                .thenReturn(tokenResponse);

        mockMvc.perform(post("/api/v1/admin/auth/totp/verify")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"challenge\":\"sample-login-challenge\",\"code\":\"123456\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.accessToken").value("mock.access.jwt"))
                .andExpect(jsonPath("$.refreshToken").value("mock.refresh.token"))
                .andExpect(jsonPath("$.tokenType").value("Bearer"))
                .andExpect(jsonPath("$.expiresIn").value(900));
    }

    @Test
    @DisplayName("7. POST /totp/enroll/verify returns 200 with recovery codes")
    void testVerifyTotpEnrollmentEndpointSuccess() throws Exception {
        AdminTotpEnrollmentVerifyResponse response = new AdminTotpEnrollmentVerifyResponse(
                "TOTP enrollment completed successfully",
                List.of("code-1", "code-2", "code-3")
        );
        when(adminAuthService.verifyTotpEnrollment(any(AdminTotpEnrollmentVerifyRequest.class)))
                .thenReturn(response);

        mockMvc.perform(post("/api/v1/admin/auth/totp/enroll/verify")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"challenge\":\"enroll-challenge\",\"code\":\"123456\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.message").value("TOTP enrollment completed successfully"))
                .andExpect(jsonPath("$.recoveryCodes.length()").value(3))
                .andExpect(jsonPath("$.recoveryCodes[0]").value("code-1"));
    }

    @Test
    @DisplayName("8. POST /recovery/verify returns 200 with tokens")
    void testVerifyRecoveryEndpointSuccess() throws Exception {
        AdminTokenResponse tokenResponse = new AdminTokenResponse(
                "mock.access.jwt",
                "mock.refresh.token",
                "Bearer",
                900
        );
        when(adminAuthService.verifyRecoveryCode(any(AdminRecoveryCodeVerifyRequest.class)))
                .thenReturn(tokenResponse);

        mockMvc.perform(post("/api/v1/admin/auth/recovery/verify")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"challenge\":\"login-challenge\",\"recoveryCode\":\"ABC123XYZ\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.accessToken").value("mock.access.jwt"))
                .andExpect(jsonPath("$.refreshToken").value("mock.refresh.token"))
                .andExpect(jsonPath("$.tokenType").value("Bearer"))
                .andExpect(jsonPath("$.expiresIn").value(900));
    }

    @Test
    @DisplayName("9. POST /recovery/verify with blank recoveryCode returns 400 validation error")
    void testVerifyRecoveryEndpointValidationError() throws Exception {
        mockMvc.perform(post("/api/v1/admin/auth/recovery/verify")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"challenge\":\"login-challenge\",\"recoveryCode\":\"\"}"))
                .andExpect(status().isBadRequest());
    }

    @Test
    @DisplayName("10. POST /recovery/verify with invalid code returns 401")
    void testVerifyRecoveryEndpointUnauthorized() throws Exception {
        when(adminAuthService.verifyRecoveryCode(any(AdminRecoveryCodeVerifyRequest.class)))
                .thenThrow(new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Invalid recovery code"));

        mockMvc.perform(post("/api/v1/admin/auth/recovery/verify")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"challenge\":\"login-challenge\",\"recoveryCode\":\"bad-code\"}"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    @DisplayName("11. POST /login returns 200 with challenge and nextStep")
    void testLoginEndpointSuccess() throws Exception {
        AdminLoginResponse loginResponse = new AdminLoginResponse(
                "mock-challenge-token",
                "TOTP_VERIFICATION",
                300
        );
        when(adminAuthService.login(any(AdminLoginRequest.class)))
                .thenReturn(loginResponse);

        mockMvc.perform(post("/api/v1/admin/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"admin_dosth\",\"password\":\"secretpassword\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.challenge").value("mock-challenge-token"))
                .andExpect(jsonPath("$.nextStep").value("TOTP_VERIFICATION"))
                .andExpect(jsonPath("$.expiresInSeconds").value(300));
    }

    @Test
    @DisplayName("12. POST /login with blank username returns 400 validation error")
    void testLoginEndpointBlankUsernameValidationError() throws Exception {
        mockMvc.perform(post("/api/v1/admin/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"\",\"password\":\"secretpassword\"}"))
                .andExpect(status().isBadRequest());
    }

    @Test
    @DisplayName("13. POST /login with blank password returns 400 validation error")
    void testLoginEndpointBlankPasswordValidationError() throws Exception {
        mockMvc.perform(post("/api/v1/admin/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"admin_dosth\",\"password\":\"\"}"))
                .andExpect(status().isBadRequest());
    }

    @Test
    @DisplayName("14. POST /login with invalid credentials returns 401")
    void testLoginEndpointUnauthorized() throws Exception {
        when(adminAuthService.login(any(AdminLoginRequest.class)))
                .thenThrow(new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Invalid username or password"));

        mockMvc.perform(post("/api/v1/admin/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"admin_dosth\",\"password\":\"wrongpassword\"}"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    @DisplayName("15. POST /totp/enroll returns 200 with secret and otpAuthUri")
    void testTotpEnrollEndpointSuccess() throws Exception {
        AdminTotpEnrollmentResponse enrollResponse = new AdminTotpEnrollmentResponse(
                "MOCKBASE32SECRET",
                "otpauth://totp/DOSTH:admin_dosth?secret=MOCKBASE32SECRET&issuer=DOSTH",
                "VERIFY_TOTP"
        );
        when(adminAuthService.startTotpEnrollment(any(AdminTotpEnrollmentRequest.class)))
                .thenReturn(enrollResponse);

        mockMvc.perform(post("/api/v1/admin/auth/totp/enroll")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"challenge\":\"mock-enroll-challenge\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.secret").value("MOCKBASE32SECRET"))
                .andExpect(jsonPath("$.otpAuthUri").value("otpauth://totp/DOSTH:admin_dosth?secret=MOCKBASE32SECRET&issuer=DOSTH"))
                .andExpect(jsonPath("$.nextStep").value("VERIFY_TOTP"));
    }

    @Test
    @DisplayName("16. POST /totp/enroll with blank challenge returns 400 validation error")
    void testTotpEnrollEndpointValidationError() throws Exception {
        mockMvc.perform(post("/api/v1/admin/auth/totp/enroll")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"challenge\":\"\"}"))
                .andExpect(status().isBadRequest());
    }

    @Test
    @DisplayName("17. POST /totp/enroll with invalid challenge returns 401")
    void testTotpEnrollEndpointUnauthorized() throws Exception {
        when(adminAuthService.startTotpEnrollment(any(AdminTotpEnrollmentRequest.class)))
                .thenThrow(new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Invalid or expired MFA challenge"));

        mockMvc.perform(post("/api/v1/admin/auth/totp/enroll")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"challenge\":\"invalid-or-expired-challenge\"}"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    @DisplayName("18. POST /login calls rate limiter with normalized username before service")
    void testLoginCallsLimiterWithNormalizedUsernameBeforeService() throws Exception {
        AdminLoginResponse loginResponse = new AdminLoginResponse(
                "mock-challenge-token",
                "TOTP_VERIFICATION",
                300
        );
        when(adminAuthService.login(any(AdminLoginRequest.class))).thenReturn(loginResponse);

        mockMvc.perform(post("/api/v1/admin/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"  Admin_Dosth  \",\"password\":\"secretpassword\"}"))
                .andExpect(status().isOk());

        InOrder inOrder = inOrder(loginAttemptLimiter, adminAuthService);
        inOrder.verify(loginAttemptLimiter).consume(eq("admin_dosth"), any());
        inOrder.verify(adminAuthService).login(any(AdminLoginRequest.class));
    }

    @Test
    @DisplayName("19. POST /login returns 429 with Retry-After when rate limit exceeded")
    void testLoginRateLimitExceeded() throws Exception {
        doThrow(new LoginRateLimitExceededException(600))
                .when(loginAttemptLimiter).consume(any(), any());

        mockMvc.perform(post("/api/v1/admin/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"admin_dosth\",\"password\":\"secretpassword\"}"))
                .andExpect(status().isTooManyRequests())
                .andExpect(header().string("Retry-After", "600"))
                .andExpect(jsonPath("$.code").value("TOO_MANY_REQUESTS"))
                .andExpect(jsonPath("$.message").value("Too many login attempts. Try again later."));

        verify(adminAuthService, never()).login(any(AdminLoginRequest.class));
    }

    @Test
    @DisplayName("20. POST /login with malformed JSON returns 400 MALFORMED_REQUEST")
    void testLoginMalformedJson() throws Exception {
        mockMvc.perform(post("/api/v1/admin/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{not valid json"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("MALFORMED_REQUEST"))
                .andExpect(jsonPath("$.message").value("Malformed request body"));
    }

    @Test
    @DisplayName("21. GET /login returns 405 METHOD_NOT_ALLOWED")
    void testLoginMethodNotAllowed() throws Exception {
        mockMvc.perform(get("/api/v1/admin/auth/login"))
                .andExpect(status().isMethodNotAllowed())
                .andExpect(jsonPath("$.code").value("METHOD_NOT_ALLOWED"));
    }

    @Test
    @DisplayName("22. POST /change-password validates blank fields and totpCode 6-digit format")
    void testChangePasswordValidationError() throws Exception {
        mockMvc.perform(post("/api/v1/admin/auth/change-password")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"\",\"currentPassword\":\"\",\"newPassword\":\"\",\"totpCode\":\"\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"))
                .andExpect(jsonPath("$.fieldErrors").isArray());

        mockMvc.perform(post("/api/v1/admin/auth/change-password")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"admin_user\",\"currentPassword\":\"OldPass@123\",\"newPassword\":\"NewPass@456\",\"totpCode\":\"12ab5\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"))
                .andExpect(jsonPath("$.fieldErrors[?(@.field == 'totpCode')].message").exists());

        verify(loginAttemptLimiter, never()).consume(any(), any(), any());
    }
}
