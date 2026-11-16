package com.dosth.backend.dto;

import jakarta.validation.constraints.NotBlank;

public record AdminTotpEnrollmentRequest(

        @NotBlank(message = "Enrollment challenge is required")
        String challenge

) {
}