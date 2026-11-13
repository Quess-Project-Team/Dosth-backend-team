package com.dosth.backend.dto;

import java.time.OffsetDateTime;

import com.dosth.backend.entity.UserStatus;

public record AdminCustomerResponse(
        Long id,
        String fullName,
        String phone,
        UserStatus status,
        OffsetDateTime registeredAt
) {
}
