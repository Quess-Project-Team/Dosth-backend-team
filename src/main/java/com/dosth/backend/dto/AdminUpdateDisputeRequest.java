package com.dosth.backend.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record AdminUpdateDisputeRequest(
        @NotBlank(message = "status is required")
        String status,

        @Size(max = 2000, message = "outcome must not exceed 2000 characters")
        String outcome,

        @Size(max = 2000, message = "note must not exceed 2000 characters")
        String note,

        String expectedStatus
) {}
