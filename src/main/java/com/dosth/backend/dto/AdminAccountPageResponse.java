package com.dosth.backend.dto;

import java.util.List;

public record AdminAccountPageResponse(
        List<AdminAccountSummaryResponse> content,
        int page,
        int size,
        long totalElements,
        int totalPages,
        boolean first,
        boolean last
) {
}
