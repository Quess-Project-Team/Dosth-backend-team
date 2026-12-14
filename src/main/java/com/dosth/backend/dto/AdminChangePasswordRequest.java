package com.dosth.backend.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;

public record AdminChangePasswordRequest(
        @NotBlank(message = "Username is required")
        String username,
        @NotBlank(message = "Current password is required")
        String currentPassword,
        @NotBlank(message = "New password is required")
        String newPassword,
        @NotBlank(message = "TOTP code is required")
        @Pattern(regexp = "^[0-9]{6}$", message = "TOTP code must be exactly 6 digits")
        String totpCode
) {
}
