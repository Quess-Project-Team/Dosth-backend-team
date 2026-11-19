package com.dosth.backend.dto;

import java.util.List;

public record AdminBookingPageResponse(
        List<AdminBookingListItemResponse> content,
        int page,
        int size,
        long totalElements,
        int totalPages,
        boolean first,
        boolean last
) {}
