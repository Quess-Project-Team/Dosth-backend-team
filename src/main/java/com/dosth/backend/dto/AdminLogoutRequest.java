package com.dosth.backend.dto;

import jakarta.validation.constraints.NotBlank;

public record AdminLogoutRequest(
        @NotBlank(message = "Refresh token is required")
        String refreshToken
) {
}

