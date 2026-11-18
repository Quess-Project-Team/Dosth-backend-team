package com.dosth.backend.dto;

import java.math.BigDecimal;
import java.time.Instant;

public record HelperLedgerEntryResponse(
        Long id,
        Long bookingId,
        Long paymentId,
        BigDecimal amount,
        Instant createdAt
) {
}
