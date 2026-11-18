package com.dosth.backend.dto;

import jakarta.validation.constraints.NotNull;

public record CreatePaymentOrderRequest(
        @NotNull(message = "bookingId is required")
        Long bookingId
) {
}
