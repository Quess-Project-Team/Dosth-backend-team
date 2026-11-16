package com.dosth.backend.dto;

import jakarta.validation.constraints.NotBlank;

public record AdminRefreshTokenRequest(
        @NotBlank(message = "Refresh token is required")
        String refreshToken
) {
}

