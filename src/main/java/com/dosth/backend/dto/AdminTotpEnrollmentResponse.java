package com.dosth.backend.dto;

public record AdminTotpEnrollmentResponse(
        String secret,
        String otpAuthUri,
        String nextStep
) {
}