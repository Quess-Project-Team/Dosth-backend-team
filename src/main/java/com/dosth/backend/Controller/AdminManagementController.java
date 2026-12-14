package com.dosth.backend.Controller;

import com.dosth.backend.common.exception.ApiException;
import com.dosth.backend.dto.AdminAccountPageResponse;
import com.dosth.backend.dto.AdminAccountSummaryResponse;
import com.dosth.backend.dto.AdminCreateRequest;
import com.dosth.backend.dto.AdminCreateResponse;
import com.dosth.backend.dto.AdminTempPasswordResetResponse;
import com.dosth.backend.service.AdminManagementService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Size;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@Validated
@RestController
@RequestMapping("/api/v1/admin/admins")
public class AdminManagementController {

    private final AdminManagementService adminManagementService;

    public AdminManagementController(AdminManagementService adminManagementService) {
        this.adminManagementService = adminManagementService;
    }

    @PostMapping
    public ResponseEntity<AdminCreateResponse> createAdmin(
            @AuthenticationPrincipal Jwt jwt,
            @Valid @RequestBody AdminCreateRequest request
    ) {
        AdminCreateResponse response = adminManagementService.createAdmin(adminId(jwt), request);
        return ResponseEntity.status(HttpStatus.CREATED)
                .cacheControl(CacheControl.noStore())
                .body(response);
    }

    @GetMapping
    public ResponseEntity<AdminAccountPageResponse> listAdmins(
            @AuthenticationPrincipal Jwt jwt,
            @RequestParam(defaultValue = "0") @Min(0) int page,
            @RequestParam(defaultValue = "20") @Min(1) @Max(100) int size,
            @RequestParam(required = false) @Size(max = 20) String status,
            @RequestParam(required = false) @Size(max = 100) String q,
            @RequestParam(defaultValue = "false") boolean includeDeleted
    ) {
        return ResponseEntity.ok(
                adminManagementService.listAdmins(adminId(jwt), page, size, status, q, includeDeleted)
        );
    }

    @PatchMapping("/{userId}/deactivate")
    public ResponseEntity<AdminAccountSummaryResponse> deactivateAdmin(
            @AuthenticationPrincipal Jwt jwt,
            @PathVariable("userId") @Min(1) Long userId
    ) {
        return ResponseEntity.ok(adminManagementService.deactivateAdmin(adminId(jwt), userId));
    }

    @PatchMapping("/{userId}/reactivate")
    public ResponseEntity<AdminAccountSummaryResponse> reactivateAdmin(
            @AuthenticationPrincipal Jwt jwt,
            @PathVariable("userId") @Min(1) Long userId
    ) {
        return ResponseEntity.ok(adminManagementService.reactivateAdmin(adminId(jwt), userId));
    }

    @DeleteMapping("/{userId}")
    public ResponseEntity<Void> deleteAdmin(
            @AuthenticationPrincipal Jwt jwt,
            @PathVariable("userId") @Min(1) Long userId
    ) {
        adminManagementService.deleteAdmin(adminId(jwt), userId);
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/{userId}/reset-password")
    public ResponseEntity<AdminTempPasswordResetResponse> resetPassword(
            @AuthenticationPrincipal Jwt jwt,
            @PathVariable("userId") @Min(1) Long userId
    ) {
        AdminTempPasswordResetResponse response = adminManagementService.resetTemporaryPassword(adminId(jwt), userId);
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(response);
    }

    private Long adminId(Jwt jwt) {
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
