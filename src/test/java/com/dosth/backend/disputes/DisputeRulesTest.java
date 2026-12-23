package com.dosth.backend.disputes;

import com.dosth.backend.common.exception.ApiException;
import com.dosth.backend.service.DisputeRules;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class DisputeRulesTest {

    @Test
    void normalizeCreateCategoryDefaultsNullToGeneralAndRejectsInvalidValues() {
        assertThat(DisputeRules.normalizeCreateCategory(null)).isEqualTo("GENERAL");
        assertThat(DisputeRules.normalizeCreateCategory("SAFETY")).isEqualTo("SAFETY");
        assertThat(DisputeRules.normalizeCreateCategory("billing_overtime")).isEqualTo("BILLING_OVERTIME");

        for (String invalid : new String[]{"", "   ", "UNKNOWN", "PAYMENT"}) {
            assertThatThrownBy(() -> DisputeRules.normalizeCreateCategory(invalid))
                    .isInstanceOf(ApiException.class)
                    .satisfies(ex -> {
                        ApiException api = (ApiException) ex;
                        assertThat(api.getStatus()).isEqualTo(HttpStatus.BAD_REQUEST);
                        assertThat(api.getCode()).isEqualTo("VALIDATION_ERROR");
                        assertThat(api.getFieldErrors()).hasSize(1);
                        assertThat(api.getFieldErrors().getFirst().field()).isEqualTo("category");
                    });
        }
    }

    @Test
    void normalizeFilterCategoryAllowsNullBlankValidAndRejectsInvalid() {
        assertThat(DisputeRules.normalizeFilterCategory(null)).isNull();
        assertThat(DisputeRules.normalizeFilterCategory("  ")).isNull();
        assertThat(DisputeRules.normalizeFilterCategory("damage")).isEqualTo("DAMAGE");

        assertThatThrownBy(() -> DisputeRules.normalizeFilterCategory("NOT_A_CAT"))
                .isInstanceOf(ApiException.class)
                .satisfies(ex -> {
                    ApiException api = (ApiException) ex;
                    assertThat(api.getStatus()).isEqualTo(HttpStatus.BAD_REQUEST);
                    assertThat(api.getCode()).isEqualTo("INVALID_PARAMETER");
                });
    }

    @Test
    void bookingStatusEligibilityMatchesUnifiedRules() {
        for (String eligible : new String[]{"STARTED", "COMPLETED", "PAID", "DISPUTED", "CANCELLED"}) {
            assertThat(DisputeRules.isBookingStatusEligible(eligible)).isTrue();
        }
        for (String rejected : new String[]{"SEARCHING", "ASSIGNED", "EN_ROUTE", "NO_HELPER", null}) {
            assertThat(DisputeRules.isBookingStatusEligible(rejected)).isFalse();
        }
    }
}
