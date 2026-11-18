package com.dosth.backend.dto;

public record AdminCustomerSummaryResponse(
        long totalCustomers,
        long activeCustomers,
        long blockedCustomers
) {
}
