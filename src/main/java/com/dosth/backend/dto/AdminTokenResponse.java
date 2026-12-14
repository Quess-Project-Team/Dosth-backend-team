package com.dosth.backend.dto;

public record AdminTokenResponse(
        String accessToken,
        String refreshToken,
        String tokenType,
        long expiresIn,
        boolean mustChangePassword
) {
    public AdminTokenResponse(
            String accessToken,
            String refreshToken,
            String tokenType,
            long expiresIn
    ) {
        this(accessToken, refreshToken, tokenType, expiresIn, false);
    }
}

