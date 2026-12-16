package com.dosth.backend.dto;

import java.time.OffsetDateTime;

public record LegalDocumentPublicResponse(
        String audience,
        String type,
        String title,
        String content,
        int version,
        OffsetDateTime updatedAt
) {
}
