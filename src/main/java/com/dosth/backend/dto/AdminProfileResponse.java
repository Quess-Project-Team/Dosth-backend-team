package com.dosth.backend.dto;

import java.time.OffsetDateTime;

public record AdminProfileResponse(
        Long userId,
        String username,
        String role,
        String accountStatus,
        boolean totpEnabled,
        OffsetDateTime createdAt,
        OffsetDateTime updatedAt,
        OffsetDateTime tokenExpiresAt,
        boolean mustChangePassword
) {
    public AdminProfileResponse(
            Long userId,
            String username,
            String role,
            String accountStatus,
            boolean totpEnabled,
            OffsetDateTime createdAt,
            OffsetDateTime updatedAt,
            OffsetDateTime tokenExpiresAt
    ) {
        this(
                userId,
                username,
                role,
                accountStatus,
                totpEnabled,
                createdAt,
                updatedAt,
                tokenExpiresAt,
                false
        );
    }
}
