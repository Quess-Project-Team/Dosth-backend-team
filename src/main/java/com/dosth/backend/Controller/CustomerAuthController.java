package com.dosth.backend.Controller;

import com.dosth.backend.dto.CustomerRegisterRequest;
import com.dosth.backend.dto.UserAuthResponse;
import com.dosth.backend.dto.UserLoginRequest;
import com.dosth.backend.dto.UserSummaryResponse;
import com.dosth.backend.service.CustomerAuthService;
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
@RequestMapping("/api/v1/auth/customer")
public class CustomerAuthController {

    private final CustomerAuthService customerAuthService;
    private final UserLoginAttemptLimiter userLoginAttemptLimiter;

    public CustomerAuthController(
            CustomerAuthService customerAuthService,
            UserLoginAttemptLimiter userLoginAttemptLimiter
    ) {
        this.customerAuthService = customerAuthService;
        this.userLoginAttemptLimiter = userLoginAttemptLimiter;
    }

    @PostMapping("/register")
    public ResponseEntity<UserSummaryResponse> register(
            @Valid @RequestBody CustomerRegisterRequest request
    ) {
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(customerAuthService.register(request));
    }

    @PostMapping("/login")
    public ResponseEntity<UserAuthResponse> login(
            @Valid @RequestBody UserLoginRequest request,
            HttpServletRequest servletRequest
    ) {
        String normalizedUsername = request.username() != null
                ? request.username().trim().toLowerCase(Locale.ROOT)
                : null;
        // Behind a reverse proxy getRemoteAddr is the proxy address, and X-Forwarded-For must not be trusted unless the team configures server.forward-headers-strategy.
        String clientIp = servletRequest.getRemoteAddr();
        userLoginAttemptLimiter.consume(normalizedUsername, clientIp);
        UserAuthResponse response = customerAuthService.login(request);
        userLoginAttemptLimiter.recordSuccess(normalizedUsername, clientIp);
        return ResponseEntity.ok(response);
    }
}
