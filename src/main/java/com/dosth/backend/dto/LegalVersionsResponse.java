package com.dosth.backend.dto;

import java.util.List;

public record LegalVersionsResponse(
        List<LegalDocumentVersionSummary> documents
) {
}
