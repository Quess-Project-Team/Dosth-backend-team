package com.dosth.backend.auth;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;

public record AdminTotpEnrollmentVerifyRequest(

        @NotBlank(message = "Enrollment challenge is required")
        String challenge,

        @NotBlank(message = "TOTP code is required")
        @Pattern(
            regexp = "\\d{6}",
            message = "TOTP code must contain exactly 6 digits"
        )
        String code

) {
}