package com.dosth.backend.auth;

import jakarta.validation.constraints.NotBlank;

public record AdminRecoveryCodeVerifyRequest(
        @NotBlank(message = "Login challenge is required")
        String challenge,

        @NotBlank(message = "Recovery code is required")
        String recoveryCode
) {
}

