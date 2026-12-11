package com.dosth.backend.validation;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

class IndianPinCodeValidatorTest {

    @ParameterizedTest
    @ValueSource(strings = {"751001", "110001", "560001", "400001", "700001", "600001", "380001", "855001"})
    void acceptsValidCivilianIndianPinCodes(String pin) {
        assertThat(IndianPinCodeValidator.hasValidFormat(pin)).isTrue();
        assertThat(IndianPinCodeValidator.isValid(pin)).isTrue();
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {
            "000000", "012345",
            "900001", "912345", "999999",
            "111111", "222222", "888888",
            "123456", "234567", "345678", "456789",
            "987654", "876543", "765432", "654321", "543210",
            "12345", "1234567", "56000a", " 560001", "560001\n"
    })
    void rejectsInvalidOrRestrictedPinCodes(String pin) {
        assertThat(IndianPinCodeValidator.isValid(pin)).isFalse();
    }

    @Test
    void distinguishesBaselineFormatFromAdditionalCivilianRules() {
        assertThat(IndianPinCodeValidator.hasValidFormat("012345")).isFalse();
        assertThat(IndianPinCodeValidator.hasValidFormat("12345")).isFalse();
        assertThat(IndianPinCodeValidator.hasValidFormat("111111")).isTrue();
        assertThat(IndianPinCodeValidator.isValid("111111")).isFalse();
        assertThat(IndianPinCodeValidator.hasValidFormat("123456")).isTrue();
        assertThat(IndianPinCodeValidator.isValid("123456")).isFalse();
        assertThat(IndianPinCodeValidator.hasValidFormat("912345")).isTrue();
        assertThat(IndianPinCodeValidator.isValid("912345")).isFalse();
    }
}
