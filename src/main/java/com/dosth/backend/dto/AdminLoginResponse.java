package com.dosth.backend.dto;

public record AdminLoginResponse(
        String challenge,
        String nextStep,
        long expiresInSeconds
) {
}