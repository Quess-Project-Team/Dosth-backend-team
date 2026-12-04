package com.dosth.backend.payments;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.dosth.backend.service.PaymentSplitCalculator;
import com.dosth.backend.service.PaymentSplitCalculator.PaymentSplit;
import java.math.BigDecimal;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class PaymentSplitCalculatorTest {

    @Test
    @DisplayName("Worked example with defaults (10% commission, 2% fee, 18% GST on fee): 450 -> 45 / 9 / 1.62 / 394.38")
    void testStandardSplitCalculation() {
        PaymentSplit split = PaymentSplitCalculator.calculate(
                new BigDecimal("450.00"),
                new BigDecimal("10.00"),
                new BigDecimal("2.00"),
                new BigDecimal("18.00"),
                null,
                null
        );

        assertThat(split.total()).isEqualByComparingTo("450.00");
        assertThat(split.commission()).isEqualByComparingTo("45.00");
        assertThat(split.gatewayFee()).isEqualByComparingTo("9.00");
        assertThat(split.gatewayTax()).isEqualByComparingTo("1.62");
        assertThat(split.helperEarning()).isEqualByComparingTo("394.38");
        assertThat(split.feeSource()).isEqualTo("ESTIMATED");

        // Invariant check
        BigDecimal sum = split.commission().add(split.gatewayFee()).add(split.gatewayTax()).add(split.helperEarning());
        assertThat(sum).isEqualByComparingTo(split.total());
    }

    @Test
    @DisplayName("Zero GST on fee: 450 -> 45 / 9 / 0 / 396.00")
    void testZeroGstPercent() {
        PaymentSplit split = PaymentSplitCalculator.calculate(
                new BigDecimal("450.00"),
                new BigDecimal("10.00"),
                new BigDecimal("2.00"),
                BigDecimal.ZERO,
                null,
                null
        );

        assertThat(split.total()).isEqualByComparingTo("450.00");
        assertThat(split.commission()).isEqualByComparingTo("45.00");
        assertThat(split.gatewayFee()).isEqualByComparingTo("9.00");
        assertThat(split.gatewayTax()).isEqualByComparingTo("0.00");
        assertThat(split.helperEarning()).isEqualByComparingTo("396.00");

        BigDecimal sum = split.commission().add(split.gatewayFee()).add(split.gatewayTax()).add(split.helperEarning());
        assertThat(sum).isEqualByComparingTo(split.total());
    }

    @Test
    @DisplayName("Actual fee and tax from gateway override estimates")
    void testActualFeeAndTaxOverrideEstimates() {
        PaymentSplit split = PaymentSplitCalculator.calculate(
                new BigDecimal("500.00"),
                new BigDecimal("10.00"),
                new BigDecimal("2.00"),
                new BigDecimal("18.00"),
                new BigDecimal("12.50"),
                new BigDecimal("2.25")
        );

        assertThat(split.total()).isEqualByComparingTo("500.00");
        assertThat(split.commission()).isEqualByComparingTo("50.00");
        assertThat(split.gatewayFee()).isEqualByComparingTo("12.50");
        assertThat(split.gatewayTax()).isEqualByComparingTo("2.25");
        // 500 - 50 - 12.50 - 2.25 = 435.25
        assertThat(split.helperEarning()).isEqualByComparingTo("435.25");
        assertThat(split.feeSource()).isEqualTo("ACTUAL");

        BigDecimal sum = split.commission().add(split.gatewayFee()).add(split.gatewayTax()).add(split.helperEarning());
        assertThat(sum).isEqualByComparingTo(split.total());
    }

    @Test
    @DisplayName("Tiny total amount floors helper earning at 0 and platform absorbs fee/tax")
    void testTinyTotalFloorsHelperAtZero() {
        PaymentSplit split = PaymentSplitCalculator.calculate(
                new BigDecimal("10.00"),
                new BigDecimal("10.00"), // commission = 1.00
                new BigDecimal("2.00"),
                new BigDecimal("18.00"),
                new BigDecimal("12.00"), // actual fee 12.00 > total 10.00
                new BigDecimal("2.00")   // actual tax 2.00
        );

        // helper cannot be negative -> 0.00
        assertThat(split.helperEarning()).isEqualByComparingTo("0.00");
        // commission absorbs shortfall: 10 - 12 - 2 = -4.00
        assertThat(split.commission()).isEqualByComparingTo("-4.00");
        assertThat(split.gatewayFee()).isEqualByComparingTo("12.00");
        assertThat(split.gatewayTax()).isEqualByComparingTo("2.00");

        BigDecimal sum = split.commission().add(split.gatewayFee()).add(split.gatewayTax()).add(split.helperEarning());
        assertThat(sum).isEqualByComparingTo(split.total());
    }

    @Test
    @DisplayName("Zero total returns zeroed split; reject negative or null total")
    void testZeroAndNegativeTotal() {
        PaymentSplit zeroSplit = PaymentSplitCalculator.calculate(
                BigDecimal.ZERO,
                new BigDecimal("10.00"),
                new BigDecimal("2.00"),
                new BigDecimal("18.00"),
                null,
                null
        );
        assertThat(zeroSplit.total()).isEqualByComparingTo("0.00");
        assertThat(zeroSplit.commission()).isEqualByComparingTo("0.00");
        assertThat(zeroSplit.gatewayFee()).isEqualByComparingTo("0.00");
        assertThat(zeroSplit.gatewayTax()).isEqualByComparingTo("0.00");
        assertThat(zeroSplit.helperEarning()).isEqualByComparingTo("0.00");

        assertThatThrownBy(() -> PaymentSplitCalculator.calculate(
                new BigDecimal("-100.00"),
                new BigDecimal("10.00"),
                new BigDecimal("2.00"),
                new BigDecimal("18.00"),
                null,
                null
        )).isInstanceOf(IllegalArgumentException.class);

        assertThatThrownBy(() -> PaymentSplitCalculator.calculate(
                null,
                new BigDecimal("10.00"),
                new BigDecimal("2.00"),
                new BigDecimal("18.00"),
                null,
                null
        )).isInstanceOf(IllegalArgumentException.class);
    }
}
