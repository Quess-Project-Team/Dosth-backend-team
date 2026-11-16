package com.dosth.backend.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record AdminCustomerUpdateRequest(
        @NotBlank
        @Size(max = 150)
        String fullName
) {
}
