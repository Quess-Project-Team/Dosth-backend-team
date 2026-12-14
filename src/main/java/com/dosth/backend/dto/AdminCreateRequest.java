package com.dosth.backend.dto;

import jakarta.validation.constraints.NotBlank;

public record AdminCreateRequest(
        @NotBlank(message = "Username is required")
        String username
) {
}
