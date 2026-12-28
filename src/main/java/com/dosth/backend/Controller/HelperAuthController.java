package com.dosth.backend.Controller;

import com.dosth.backend.dto.HelperRegisterRequest;
import com.dosth.backend.dto.UserAuthResponse;
import com.dosth.backend.dto.UserLoginRequest;
import com.dosth.backend.dto.UserSummaryResponse;
import com.dosth.backend.security.ClientIpResolver;
import com.dosth.backend.service.AuthRateLimitService;
import com.dosth.backend.service.HelperAuthService;
import com.dosth.backend.service.RedisUserLoginAttemptLimiter;
import com.dosth.backend.service.UserLoginAttemptLimiter;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import java.util.Locale;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/auth/helper")
public class HelperAuthController {

    private final HelperAuthService helperAuthService;
    private final UserLoginAttemptLimiter userLoginAttemptLimiter;
    private final AuthRateLimitService authRateLimitService;
    private final ClientIpResolver clientIpResolver;

    public HelperAuthController(
            HelperAuthService helperAuthService,
            UserLoginAttemptLimiter userLoginAttemptLimiter,
            AuthRateLimitService authRateLimitService,
            ClientIpResolver clientIpResolver
    ) {
        this.helperAuthService = helperAuthService;
        this.userLoginAttemptLimiter = userLoginAttemptLimiter;
        this.authRateLimitService = authRateLimitService;
        this.clientIpResolver = clientIpResolver;
    }

    @PostMapping("/register")
    public ResponseEntity<UserSummaryResponse> register(
            @Valid @RequestBody HelperRegisterRequest request
    ) {
        authRateLimitService.consumeHelperRegister(clientIpResolver.resolveCurrent());
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(helperAuthService.register(request));
    }

    @PostMapping("/login")
    public ResponseEntity<UserAuthResponse> login(
            @Valid @RequestBody UserLoginRequest request,
            HttpServletRequest servletRequest
    ) {
        String normalizedUsername = request.username() != null
                ? request.username().trim().toLowerCase(Locale.ROOT)
                : null;
        String clientIp = clientIpResolver.resolve(servletRequest);
        userLoginAttemptLimiter.consume(
                RedisUserLoginAttemptLimiter.SURFACE_HELPER_LOGIN,
                normalizedUsername,
                clientIp
        );
        UserAuthResponse response = helperAuthService.login(request);
        userLoginAttemptLimiter.recordSuccess(
                RedisUserLoginAttemptLimiter.SURFACE_HELPER_LOGIN,
                normalizedUsername,
                clientIp
        );
        return ResponseEntity.ok(response);
    }
}
