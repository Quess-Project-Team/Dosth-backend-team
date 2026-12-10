package com.dosth.backend.validation;

import com.dosth.backend.common.exception.ApiException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.HttpStatus;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class CustomerNameValidatorTest {
    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {" ", "\u00a0", "A", "\uD801\uDC00"})
    void invalidSuppliedNamesUseTheFullNameFieldWithoutEchoingInput(String value) {
        assertThatThrownBy(() -> CustomerNameValidator.normalize(value))
                .isInstanceOfSatisfying(ApiException.class, error -> {
                    assertThat(error.getStatus()).isEqualTo(HttpStatus.BAD_REQUEST);
                    assertThat(error.getCode()).isEqualTo("VALIDATION_ERROR");
                    assertThat(error.getMessage()).isEqualTo("Request validation failed");
                    assertThat(error.getFieldErrors()).singleElement()
                            .satisfies(field -> assertThat(field.field()).isEqualTo("fullName"));
                });
    }

    @Test
    void retainsExistingInputLengthLimitAndCountsMinimumInCodePoints() {
        assertThat(CustomerNameValidator.normalize("A".repeat(150))).hasSize(150);
        assertThat(CustomerNameValidator.normalize("\uD801\uDC00".repeat(75))).hasSize(150);
        assertThat(CustomerNameValidator.normalize("A.")).isEqualTo("A.");
        assertThatThrownBy(() -> CustomerNameValidator.normalize("A".repeat(151)))
                .isInstanceOf(ApiException.class);
        assertThatThrownBy(() -> CustomerNameValidator.normalize("\uD801\uDC00".repeat(76)))
                .isInstanceOf(ApiException.class);
    }
}
