package com.dosth.backend.dto;

import java.util.List;

public record AdminPaymentPageResponse(
        List<AdminPaymentResponse> content,
        int page,
        int size,
        long totalElements,
        int totalPages,
        boolean first,
        boolean last
) {
}
