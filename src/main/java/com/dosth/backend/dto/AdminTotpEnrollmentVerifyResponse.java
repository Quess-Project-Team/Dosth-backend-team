package com.dosth.backend.dto;

import java.util.List;

public record AdminTotpEnrollmentVerifyResponse(
        String message,
        List<String> recoveryCodes
) {
}

