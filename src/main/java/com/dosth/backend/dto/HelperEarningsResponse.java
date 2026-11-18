package com.dosth.backend.dto;

import java.math.BigDecimal;
import java.util.List;
import java.time.Instant;
import java.time.LocalDate;

public record HelperEarningsResponse(
        BigDecimal totalEarned,
        int totalJobs,
        List<HelperLedgerEntryResponse> entries,
        int page,
        int size,
        long totalElements,
        int totalPages,
        String currency,
        BigDecimal grossAmount,
        BigDecimal commissionAmount,
        BigDecimal gatewayFeeAmount,
        BigDecimal gatewayTaxAmount,
        BigDecimal totalDeductions,
        BigDecimal adjustmentAmount,
        String earningsSource,
        String payoutStatus,
        String dateBasis,
        LocalDate from,
        LocalDate to,
        String zone,
        String period,
        Instant serverTime
) {
    public HelperEarningsResponse(BigDecimal totalEarned,int totalJobs,List<HelperLedgerEntryResponse> entries,int page,int size,long totalElements,int totalPages){
        this(totalEarned,totalJobs,entries,page,size,totalElements,totalPages,null,null,null,null,null,null,null,
                "PAYMENT_LEDGER","NOT_TRACKED","LEDGER_CREATED_AT",null,null,"UTC","ALL",null);
    }
}
