package com.dosth.backend.dto;

public record AdminTempPasswordResetResponse(
        Long userId,
        String username,
        String temporaryPassword,
        boolean mustChangePassword
) {
}
