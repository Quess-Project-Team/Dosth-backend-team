package com.dosth.backend.dto;

import java.math.BigDecimal;
import java.util.List;

public record HelperEarningsResponse(
        BigDecimal totalEarned,
        int totalJobs,
        List<HelperLedgerEntryResponse> entries,
        int page,
        int size,
        long totalElements,
        int totalPages
) {
}
