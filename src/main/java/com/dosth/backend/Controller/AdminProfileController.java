package com.dosth.backend.Controller;

import com.dosth.backend.dto.AdminProfileResponse;
import com.dosth.backend.service.AdminProfileService;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/admin/auth/me")
public class AdminProfileController {

    private final AdminProfileService adminProfileService;

    public AdminProfileController(AdminProfileService adminProfileService) {
        this.adminProfileService = adminProfileService;
    }

    @GetMapping
    public ResponseEntity<AdminProfileResponse> me(@AuthenticationPrincipal Jwt jwt) {
        return ResponseEntity.ok(adminProfileService.getProfile(jwt));
    }
}
