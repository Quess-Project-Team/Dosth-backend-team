package com.dosth.backend.Controller;

import com.dosth.backend.dto.LogoutRequest;
import com.dosth.backend.dto.RefreshTokenRequest;
import com.dosth.backend.dto.UserAuthResponse;
import com.dosth.backend.dto.UserSummaryResponse;
import com.dosth.backend.service.UserAccountService;
import com.dosth.backend.service.UserTokenService;
import jakarta.validation.Valid;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/auth")
public class AuthSessionController {

    private final UserTokenService userTokenService;
    private final UserAccountService userAccountService;

    public AuthSessionController(
            UserTokenService userTokenService,
            UserAccountService userAccountService
    ) {
        this.userTokenService = userTokenService;
        this.userAccountService = userAccountService;
    }

    @PostMapping("/refresh")
    public ResponseEntity<UserAuthResponse> refresh(
            @Valid @RequestBody RefreshTokenRequest request
    ) {
        return ResponseEntity.ok(userTokenService.rotateRefreshToken(request.refreshToken()));
    }

    @PostMapping("/logout")
    public ResponseEntity<Void> logout(
            @Valid @RequestBody LogoutRequest request
    ) {
        userTokenService.revokeRefreshToken(request.refreshToken());
        return ResponseEntity.noContent().build();
    }

    @GetMapping("/me")
    public ResponseEntity<UserSummaryResponse> me(
            @AuthenticationPrincipal Jwt jwt
    ) {
        Long userId = Long.valueOf(jwt.getSubject());
        return ResponseEntity.ok(userAccountService.me(userId));
    }
}
