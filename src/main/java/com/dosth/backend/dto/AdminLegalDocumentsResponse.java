package com.dosth.backend.dto;

import java.util.List;

public record AdminLegalDocumentsResponse(
        List<AdminLegalDocumentResponse> documents
) {
}
