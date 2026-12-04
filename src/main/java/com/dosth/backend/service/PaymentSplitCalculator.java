package com.dosth.backend.service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class PaymentSplitCalculator {

    private static final Logger log = LoggerFactory.getLogger(PaymentSplitCalculator.class);
    private static final BigDecimal HUNDRED = new BigDecimal("100");
    private static final BigDecimal ZERO = BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP);

    private PaymentSplitCalculator() {
    }

    public record PaymentSplit(
            BigDecimal total,
            BigDecimal commission,
            BigDecimal gatewayFee,
            BigDecimal gatewayTax,
            BigDecimal helperEarning,
            String feeSource
    ) {
    }

    public static PaymentSplit calculate(
            BigDecimal total,
            BigDecimal commissionPercent,
            BigDecimal feePercent,
            BigDecimal gstPercentOnFee,
            BigDecimal actualFee,
            BigDecimal actualTax
    ) {
        if (total == null || total.compareTo(BigDecimal.ZERO) < 0) {
            throw new IllegalArgumentException("Total amount must not be negative");
        }
        if (commissionPercent == null || commissionPercent.compareTo(BigDecimal.ZERO) < 0) {
            throw new IllegalArgumentException("Commission percent must be non-negative");
        }
        if (total.compareTo(BigDecimal.ZERO) == 0) {
            String zeroSource = actualFee != null ? "ACTUAL" : "ESTIMATED";
            return new PaymentSplit(ZERO, ZERO, ZERO, ZERO, ZERO, zeroSource);
        }

        BigDecimal scaledTotal = total.setScale(2, RoundingMode.HALF_UP);

        BigDecimal commission = scaledTotal
                .multiply(commissionPercent)
                .divide(HUNDRED, 2, RoundingMode.HALF_UP);

        BigDecimal fee;
        BigDecimal tax;
        String feeSource;

        if (actualFee != null) {
            fee = actualFee.setScale(2, RoundingMode.HALF_UP);
            tax = actualTax != null ? actualTax.setScale(2, RoundingMode.HALF_UP) : ZERO;
            feeSource = "ACTUAL";
        } else {
            BigDecimal safeFeePercent = feePercent != null ? feePercent : ZERO;
            BigDecimal safeGstPercent = gstPercentOnFee != null ? gstPercentOnFee : ZERO;

            fee = scaledTotal
                    .multiply(safeFeePercent)
                    .divide(HUNDRED, 2, RoundingMode.HALF_UP);

            tax = fee
                    .multiply(safeGstPercent)
                    .divide(HUNDRED, 2, RoundingMode.HALF_UP);

            feeSource = "ESTIMATED";
        }

        BigDecimal helperEarning = scaledTotal
                .subtract(commission)
                .subtract(fee)
                .subtract(tax);

        if (helperEarning.compareTo(BigDecimal.ZERO) < 0) {
            log.warn("Helper earning computed to negative ({}) for total {}. Flooring helper at 0 and adjusting commission.",
                    helperEarning, scaledTotal);
            helperEarning = ZERO;
            commission = scaledTotal.subtract(fee).subtract(tax);
        }

        // Enforce invariant: commission + fee + tax + helperEarning == total
        BigDecimal sum = commission.add(fee).add(tax).add(helperEarning);
        BigDecimal diff = scaledTotal.subtract(sum);
        if (diff.compareTo(BigDecimal.ZERO) != 0) {
            helperEarning = helperEarning.add(diff);
        }

        return new PaymentSplit(scaledTotal, commission, fee, tax, helperEarning, feeSource);
    }
}
