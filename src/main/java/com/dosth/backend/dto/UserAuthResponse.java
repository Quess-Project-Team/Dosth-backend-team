package com.dosth.backend.dto;

public record UserAuthResponse(
    String accessToken,
    String refreshToken,
    String tokenType,
    long expiresIn,
    UserSummaryResponse user
) {}
