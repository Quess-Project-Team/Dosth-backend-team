package com.dosth.backend.dto;

import java.time.OffsetDateTime;

public record AdminLegalDocumentResponse(
        String audience,
        String type,
        String content,
        int version,
        OffsetDateTime updatedAt,
        Long updatedBy
) {
}
