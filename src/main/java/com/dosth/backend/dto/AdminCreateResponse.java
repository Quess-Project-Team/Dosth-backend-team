package com.dosth.backend.dto;

import java.time.OffsetDateTime;

public record AdminCreateResponse(
        Long userId,
        String username,
        String status,
        boolean mustChangePassword,
        OffsetDateTime createdAt,
        String temporaryPassword
) {
}
