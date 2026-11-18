package com.dosth.backend.dto;

import java.math.BigDecimal;
import java.time.Instant;

public record HelperLedgerEntryResponse(
        Long id,
        Long bookingId,
        Long paymentId,
        BigDecimal amount,
        Instant createdAt,
        String currency,
        String entryType,
        BigDecimal grossAmount,
        BigDecimal commissionAmount,
        BigDecimal gatewayFeeAmount,
        BigDecimal gatewayTaxAmount,
        BigDecimal totalDeductions,
        String paymentStatus
) {
    public HelperLedgerEntryResponse(Long id,Long bookingId,Long paymentId,BigDecimal amount,Instant createdAt){
        this(id,bookingId,paymentId,amount,createdAt,null,null,null,null,null,null,null,null);
    }
}
