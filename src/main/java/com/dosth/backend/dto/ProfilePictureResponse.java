package com.dosth.backend.dto;

import java.time.OffsetDateTime;

public record ProfilePictureResponse(
        boolean hasProfilePicture,
        String profilePictureVersion,
        String profilePictureUrl,
        String mediaType,
        long sizeBytes,
        OffsetDateTime updatedAt
) {}
