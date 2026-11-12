package com.dosth.backend.admin;

import java.util.List;

public record AdminCustomerPageResponse(
        List<AdminCustomerResponse> content,
        int page,
        int size,
        long totalElements,
        int totalPages,
        boolean first,
        boolean last
) {
}
