package com.dosth.backend.auth;

public record AdminTokenResponse(
        String accessToken,
        String refreshToken,
        String tokenType,
        long expiresIn
) {
}

