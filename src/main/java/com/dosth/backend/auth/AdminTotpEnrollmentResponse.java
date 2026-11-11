package com.dosth.backend.auth;

public record AdminTotpEnrollmentResponse(
        String secret,
        String otpAuthUri,
        String nextStep
) {
}