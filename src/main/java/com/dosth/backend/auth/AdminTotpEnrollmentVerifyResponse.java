package com.dosth.backend.auth;

import java.util.List;

public record AdminTotpEnrollmentVerifyResponse(
        String message,
        List<String> recoveryCodes
) {
}

