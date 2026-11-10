package com.dosth.backend.auth;

public record AdminLoginResponse(
        String challenge,
        String nextStep,
        long expiresInSeconds
) {
}