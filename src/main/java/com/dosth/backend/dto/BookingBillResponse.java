package com.dosth.backend.dto;

import java.math.BigDecimal;

public record BookingBillResponse(
        Long bookingId,
        BigDecimal hourlyRate,
        BigDecimal minimumHours,
        int actualMinutes,
        int billableMinutes,
        BigDecimal subtotal,
        BigDecimal commissionPercent,
        BigDecimal commissionAmount,
        BigDecimal totalAmount,
        PaymentSplitResponse split,
        String billingState,
        String durationBasis,
        String currency
) {
    public BookingBillResponse(Long bookingId,BigDecimal hourlyRate,BigDecimal minimumHours,int actualMinutes,int billableMinutes,BigDecimal subtotal,BigDecimal commissionPercent,BigDecimal commissionAmount,BigDecimal totalAmount,PaymentSplitResponse split){
        this(bookingId,hourlyRate,minimumHours,actualMinutes,billableMinutes,subtotal,commissionPercent,commissionAmount,totalAmount,split,null,null,null);
    }
}
