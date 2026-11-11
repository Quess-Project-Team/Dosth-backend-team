package com.dosth.backend.auth;

import jakarta.validation.constraints.NotBlank;

public record AdminTotpEnrollmentRequest(

        @NotBlank(message = "Enrollment challenge is required")
        String challenge

) {
}