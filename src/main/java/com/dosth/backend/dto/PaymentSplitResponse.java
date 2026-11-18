package com.dosth.backend.dto;

import java.math.BigDecimal;

public record PaymentSplitResponse(
        BigDecimal commission,
        BigDecimal gatewayFee,
        BigDecimal gatewayTax,
        BigDecimal helperEarning,
        String feeSource
) {
}
