package com.dosth.backend.dto;

import java.time.OffsetDateTime;

public record LegalDocumentVersionSummary(
        String audience,
        String type,
        int version,
        OffsetDateTime updatedAt
) {
}
