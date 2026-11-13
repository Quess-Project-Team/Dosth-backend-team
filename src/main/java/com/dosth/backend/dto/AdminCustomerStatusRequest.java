package com.dosth.backend.dto;

import com.dosth.backend.entity.UserStatus;
import jakarta.validation.constraints.NotNull;

public record AdminCustomerStatusRequest(
        @NotNull UserStatus status
) {
}
