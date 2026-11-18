package com.dosth.backend.dto;

import java.time.OffsetDateTime;

public record AdminCustomerResponse(
        Long id,
        String fullName,
        String phone,
        String email,
        AdminCustomerStatus status,
        OffsetDateTime registeredAt
) {
}
