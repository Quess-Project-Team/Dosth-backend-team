package com.dosth.backend.validation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.dosth.backend.common.exception.ApiException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.HttpStatus;

class CategoryNameValidatorTest {

    @ParameterizedTest
    @ValueSource(strings = {
        "12345",
        "00000",
        "@#$%",
        "!!!",
        "---",
        "123@#$"
    })
    @DisplayName("Rejects numeric-only and special-character-only category names (Bug_054, Bug_055)")
    void rejectsNamesWithoutAlphabeticCharacters(String input) {
        assertThatThrownBy(() -> CategoryNameValidator.normalize(input))
                .isInstanceOf(ApiException.class)
                .satisfies(ex -> {
                    ApiException apiEx = (ApiException) ex;
                    assertThat(apiEx.getStatus()).isEqualTo(HttpStatus.BAD_REQUEST);
                    assertThat(apiEx.getCode()).isEqualTo("VALIDATION_ERROR");
                    assertThat(apiEx.getFieldErrors()).anySatisfy(err -> {
                        assertThat(err.field()).isEqualTo("name");
                        assertThat(err.message())
                                .isEqualTo("Category name must contain at least one valid alphabetic character.");
                    });
                });
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"   ", "\t", "A"})
    @DisplayName("Rejects null, empty, whitespace-only, and single-character category names")
    void rejectsBlankOrTooShortNames(String input) {
        assertThatThrownBy(() -> CategoryNameValidator.normalize(input))
                .isInstanceOf(ApiException.class)
                .satisfies(ex -> {
                    ApiException apiEx = (ApiException) ex;
                    assertThat(apiEx.getStatus()).isEqualTo(HttpStatus.BAD_REQUEST);
                    assertThat(apiEx.getCode()).isEqualTo("VALIDATION_ERROR");
                });
    }

    @Test
    @DisplayName("Rejects category names exceeding 120 characters or containing control characters")
    void rejectsTooLongAndControlCharacterNames() {
        assertThatThrownBy(() -> CategoryNameValidator.normalize("A".repeat(121)))
                .isInstanceOf(ApiException.class)
                .satisfies(ex -> assertThat(((ApiException) ex).getStatus()).isEqualTo(HttpStatus.BAD_REQUEST));

        assertThatThrownBy(() -> CategoryNameValidator.normalize("Clean\u0000ing"))
                .isInstanceOf(ApiException.class)
                .satisfies(ex -> assertThat(((ApiException) ex).getStatus()).isEqualTo(HttpStatus.BAD_REQUEST));
    }

    @ParameterizedTest
    @CsvSource({
        "Cleaning, Cleaning",
        "Home Cleaning, Home Cleaning",
        "Electrical Services, Electrical Services",
        "AC Repair 24, AC Repair 24",
        "AC & Refrigerator Repair, AC & Refrigerator Repair",
        "Deep-Cleaning, Deep-Cleaning",
        "'  Cleaning  ', Cleaning",
        "'Home   Cleaning', Home Cleaning",
        "AB, AB",
        "सफाई सेवा, सफाई सेवा",
        "Limpieza Rápida, Limpieza Rápida"
    })
    @DisplayName("Accepts and normalizes valid category names including alphanumeric, punctuation, and Unicode")
    void acceptsAndNormalizesValidNames(String input, String expected) {
        assertThat(CategoryNameValidator.normalize(input)).isEqualTo(expected);
    }

    @Test
    @DisplayName("Accepts category name at exact 120-character maximum boundary")
    void acceptsMaxLengthBoundary() {
        String maxName = "A".repeat(120);
        assertThat(CategoryNameValidator.normalize(maxName)).isEqualTo(maxName);
    }
}
