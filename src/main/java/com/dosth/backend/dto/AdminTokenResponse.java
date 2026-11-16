package com.dosth.backend.dto;

public record AdminTokenResponse(
        String accessToken,
        String refreshToken,
        String tokenType,
        long expiresIn
) {
}

