package com.dosth.backend.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import java.math.BigDecimal;
import org.junit.jupiter.api.Test;

class ScheduledCapacityPolicyTest {
    @Test void reservesOneHelperWhenLowSupplyCannotRepresentTheConfiguredFractionalBuffer() {
        assertThat(ScheduledCapacityPolicy.reservableHelpers(0, new BigDecimal("0.20"))).isZero();
        assertThat(ScheduledCapacityPolicy.reservableHelpers(1, new BigDecimal("0.20"))).isEqualTo(1);
        assertThat(ScheduledCapacityPolicy.reservableHelpers(1, BigDecimal.ZERO)).isEqualTo(1);
        assertThat(ScheduledCapacityPolicy.reservableHelpers(1, BigDecimal.ONE)).isZero();
    }

    @Test void preservesTheExistingBufferCalculationForPoolsOfTwoOrMore() {
        assertThat(ScheduledCapacityPolicy.reservableHelpers(2, new BigDecimal("0.20"))).isEqualTo(1);
        assertThat(ScheduledCapacityPolicy.reservableHelpers(5, new BigDecimal("0.20"))).isEqualTo(4);
        assertThat(ScheduledCapacityPolicy.reservableHelpers(10, new BigDecimal("0.20"))).isEqualTo(8);
        assertThat(ScheduledCapacityPolicy.reservableHelpers(2, BigDecimal.ONE)).isZero();
    }

    @Test void labelsLowSupplyWithoutClaimingHistoricalConfidence() {
        assertThat(ScheduledCapacityPolicy.confidence(0)).isEqualTo("NONE");
        assertThat(ScheduledCapacityPolicy.confidence(4)).isEqualTo("LOW");
        assertThat(ScheduledCapacityPolicy.confidence(5)).isEqualTo("STANDARD");
    }

    @Test void rejectsInvalidInputs() {
        assertThatThrownBy(() -> ScheduledCapacityPolicy.reservableHelpers(-1, BigDecimal.ZERO))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> ScheduledCapacityPolicy.reservableHelpers(1, new BigDecimal("1.1")))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> ScheduledCapacityPolicy.reservableHelpers(1, new BigDecimal("-0.1")))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> ScheduledCapacityPolicy.reservableHelpers(1, null))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
