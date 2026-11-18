package com.dosth.backend.payments;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.dosth.backend.service.BillCalculator;
import com.dosth.backend.service.BillCalculator.CalculatedBill;
import java.math.BigDecimal;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class BillCalculatorTest {

    @Test
    @DisplayName("90 minutes @ 300/hr = 450.00")
    void testNinetyMinutesAtThreeHundred() {
        CalculatedBill bill = BillCalculator.calculate(
                90,
                new BigDecimal("300.00"),
                BigDecimal.ZERO,
                new BigDecimal("10.00")
        );

        assertThat(bill.actualMinutes()).isEqualTo(90);
        assertThat(bill.billableMinutes()).isEqualTo(90);
        assertThat(bill.totalAmount()).isEqualByComparingTo("450.00");
        assertThat(bill.commissionAmount()).isEqualByComparingTo("45.00");
    }

    @Test
    @DisplayName("20 minutes with 1 hour minimum = 60 billable minutes")
    void testMinimumHoursApplies() {
        CalculatedBill bill = BillCalculator.calculate(
                20,
                new BigDecimal("300.00"),
                new BigDecimal("1.00"),
                new BigDecimal("10.00")
        );

        assertThat(bill.actualMinutes()).isEqualTo(20);
        assertThat(bill.billableMinutes()).isEqualTo(60);
        assertThat(bill.totalAmount()).isEqualByComparingTo("300.00");
    }

    @Test
    @DisplayName("31 minutes rounds up to 60 billable minutes (30-minute block boundary)")
    void testThirtyMinuteBlockRounding() {
        CalculatedBill bill = BillCalculator.calculate(
                31,
                new BigDecimal("300.00"),
                BigDecimal.ZERO,
                new BigDecimal("10.00")
        );

        assertThat(bill.actualMinutes()).isEqualTo(31);
        assertThat(bill.billableMinutes()).isEqualTo(60);
        assertThat(bill.totalAmount()).isEqualByComparingTo("300.00");
    }

    @Test
    @DisplayName("Reject negative minutes or negative rates")
    void testRejectionOfInvalidInputs() {
        assertThatThrownBy(() -> BillCalculator.calculate(
                -5,
                new BigDecimal("300.00"),
                BigDecimal.ZERO,
                BigDecimal.TEN
        )).isInstanceOf(IllegalArgumentException.class);

        assertThatThrownBy(() -> BillCalculator.calculate(
                30,
                new BigDecimal("-300.00"),
                BigDecimal.ZERO,
                BigDecimal.TEN
        )).isInstanceOf(IllegalArgumentException.class);
    }
}
