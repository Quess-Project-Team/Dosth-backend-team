package com.dosth.backend.dto;

import java.util.List;
import java.util.Map;

public record AdminDisputePageResponse(
        List<AdminDisputeListItemResponse> content,
        int page,
        int size,
        long totalElements,
        int totalPages,
        boolean first,
        boolean last,
        Map<String, Long> statusCounts
) {}
