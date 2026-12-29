package com.dosth.backend.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import java.math.BigDecimal;
import org.junit.jupiter.api.Test;

class ScheduledCapacityPolicyTest {
    @Test void reservesWholeHelperUnitsAfterConfiguredBuffer() {
        assertThat(ScheduledCapacityPolicy.reservableHelpers(0, new BigDecimal("0.20"))).isZero();
        assertThat(ScheduledCapacityPolicy.reservableHelpers(1, new BigDecimal("0.20"))).isZero();
        assertThat(ScheduledCapacityPolicy.reservableHelpers(5, new BigDecimal("0.20"))).isEqualTo(4);
        assertThat(ScheduledCapacityPolicy.reservableHelpers(10, new BigDecimal("0.20"))).isEqualTo(8);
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
    }
}
