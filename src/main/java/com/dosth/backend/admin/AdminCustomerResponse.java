package com.dosth.backend.admin;

import java.time.OffsetDateTime;

import com.dosth.backend.users.UserStatus;

public record AdminCustomerResponse(
        Long id,
        String fullName,
        String phone,
        UserStatus status,
        OffsetDateTime registeredAt
) {
}
