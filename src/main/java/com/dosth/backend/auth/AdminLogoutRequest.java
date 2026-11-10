package com.dosth.backend.auth;

import jakarta.validation.constraints.NotBlank;

public record AdminLogoutRequest(
        @NotBlank(message = "Refresh token is required")
        String refreshToken
) {
}

