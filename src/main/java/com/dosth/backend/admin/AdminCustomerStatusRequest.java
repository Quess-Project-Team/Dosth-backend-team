package com.dosth.backend.admin;

import com.dosth.backend.users.UserStatus;
import jakarta.validation.constraints.NotNull;

public record AdminCustomerStatusRequest(
        @NotNull UserStatus status
) {
}
