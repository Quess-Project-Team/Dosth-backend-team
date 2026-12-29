package com.dosth.backend.Controller;

import com.dosth.backend.common.exception.ApiException;
import com.dosth.backend.dto.AdminChangePasswordRequest;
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
import com.dosth.backend.security.ClientIpResolver;
import com.dosth.backend.service.AdminAuthService;
import com.dosth.backend.service.AuthInputNormalizer;
import com.dosth.backend.service.AuthRateLimitService;
import com.dosth.backend.service.LoginAttemptLimiter;
import com.dosth.backend.service.RedisLoginAttemptLimiter;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import java.util.Locale;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/admin/auth")
public class AdminAuthController {

    private final AdminAuthService adminAuthService;
    private final LoginAttemptLimiter loginAttemptLimiter;
    private final AuthRateLimitService authRateLimitService;
    private final ClientIpResolver clientIpResolver;

    public AdminAuthController(
            AdminAuthService adminAuthService,
            LoginAttemptLimiter loginAttemptLimiter,
            AuthRateLimitService authRateLimitService,
            ClientIpResolver clientIpResolver
    ) {
        this.adminAuthService = adminAuthService;
        this.loginAttemptLimiter = loginAttemptLimiter;
        this.authRateLimitService = authRateLimitService;
        this.clientIpResolver = clientIpResolver;
    }

    // Step 1: Username and password authentication.
    @PostMapping("/login")
    public ResponseEntity<AdminLoginResponse> login(
            @Valid @RequestBody AdminLoginRequest request,
            HttpServletRequest servletRequest
    ) {
        String normalizedUsername = request.username() != null
                ? request.username().trim().toLowerCase(Locale.ROOT)
                : null;
        String clientIp = clientIpResolver.resolve(servletRequest);
        loginAttemptLimiter.consume(normalizedUsername, clientIp);
        AdminLoginResponse response = adminAuthService.login(request);
        loginAttemptLimiter.recordSuccess(normalizedUsername, clientIp);
        return ResponseEntity.ok(response);
    }

    // Step 2: Start TOTP enrollment.
    @PostMapping("/totp/enroll")
    public ResponseEntity<AdminTotpEnrollmentResponse> startTotpEnrollment(
            @Valid @RequestBody AdminTotpEnrollmentRequest request,
            HttpServletRequest servletRequest
    ) {
        authRateLimitService.consumeAdminMfa(clientIpResolver.resolve(servletRequest));
        return ResponseEntity.ok(
                adminAuthService.startTotpEnrollment(request)
        );
    }

    // Step 3: Verify TOTP, activate enrollment, and retrieve initial recovery codes.
    @PostMapping("/totp/enroll/verify")
    public ResponseEntity<AdminTotpEnrollmentVerifyResponse> verifyTotpEnrollment(
            @Valid @RequestBody AdminTotpEnrollmentVerifyRequest request,
            HttpServletRequest servletRequest
    ) {
        authRateLimitService.consumeAdminMfa(clientIpResolver.resolve(servletRequest));
        return ResponseEntity.ok(
                adminAuthService.verifyTotpEnrollment(request)
        );
    }

    // Step 4: Normal login TOTP verification.
    @PostMapping("/totp/verify")
    public ResponseEntity<AdminTokenResponse> verifyTotp(
            @Valid @RequestBody AdminTotpVerifyRequest request,
            HttpServletRequest servletRequest
    ) {
        authRateLimitService.consumeAdminMfa(clientIpResolver.resolve(servletRequest));
        return ResponseEntity.ok(
                adminAuthService.verifyTotp(request)
        );
    }

    // Step 5: Normal login recovery code verification.
    @PostMapping("/recovery/verify")
    public ResponseEntity<AdminTokenResponse> verifyRecoveryCode(
            @Valid @RequestBody AdminRecoveryCodeVerifyRequest request,
            HttpServletRequest servletRequest
    ) {
        authRateLimitService.consumeAdminMfa(clientIpResolver.resolve(servletRequest));
        return ResponseEntity.ok(
                adminAuthService.verifyRecoveryCode(request)
        );
    }

    // Step 6: Refresh access and refresh tokens.
    @PostMapping("/refresh")
    public ResponseEntity<AdminTokenResponse> refreshToken(
            @Valid @RequestBody AdminRefreshTokenRequest request
    ) {
        return ResponseEntity.ok(
                adminAuthService.refreshToken(request)
        );
    }

    // Step 7: Logout and revoke refresh token.
    @PostMapping("/logout")
    public ResponseEntity<AdminMessageResponse> logout(
            @Valid @RequestBody AdminLogoutRequest request
    ) {
        return ResponseEntity.ok(
                adminAuthService.logout(request)
        );
    }

    // Step 8: Authenticated password change (allowed even when must_change_password = true).
    @PostMapping("/change-password")
    public ResponseEntity<AdminTokenResponse> changePassword(
            @AuthenticationPrincipal Jwt jwt,
            @Valid @RequestBody AdminChangePasswordRequest request,
            HttpServletRequest servletRequest
    ) {
        Long userId = parseAdminUserId(jwt);
        AuthInputNormalizer.validateNewPasswordRequest(request.newPassword(), request.currentPassword());
        String limiterKey = "pwchange:" + userId;
        String clientIp = clientIpResolver.resolve(servletRequest);
        loginAttemptLimiter.consume(RedisLoginAttemptLimiter.SURFACE_ADMIN_PWCHANGE, limiterKey, clientIp);
        AdminTokenResponse response = adminAuthService.changePassword(userId, request);
        loginAttemptLimiter.recordSuccess(RedisLoginAttemptLimiter.SURFACE_ADMIN_PWCHANGE, limiterKey, clientIp);
        return ResponseEntity.ok(response);
    }

    private Long parseAdminUserId(Jwt jwt) {
        if (jwt == null || jwt.getSubject() == null || jwt.getSubject().isBlank()) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "ACCOUNT_INACTIVE", "Admin account is not active");
        }
        try {
            return Long.valueOf(jwt.getSubject().trim());
        } catch (NumberFormatException ex) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "ACCOUNT_INACTIVE", "Admin account is not active");
        }
    }
}
