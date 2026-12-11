package com.dosth.backend.validation;

import java.util.regex.Pattern;

/**
 * Shared validator for Indian 6-digit civilian PIN / postal codes.
 *
 * <p>Validates format only (not whether the PIN is assigned to an active post office):
 * 6 ASCII digits starting with {@code 1}-{@code 8} (excluding {@code 0} and {@code 9}
 * reserved for the Army Postal Service), rejecting six identical digits and ascending
 * or descending straight runs of six consecutive digits.
 */
public final class IndianPinCodeValidator {

    private static final Pattern BASIC_PIN_PATTERN = Pattern.compile("\\A[1-9][0-9]{5}\\z");

    private IndianPinCodeValidator() {
    }

    /**
     * Checks the baseline 6-digit non-zero-leading Indian PIN format ({@code [1-9][0-9]{5}}).
     */
    public static boolean hasValidFormat(String value) {
        return value != null && BASIC_PIN_PATTERN.matcher(value).matches();
    }

    /**
     * Checks all civilian Indian PIN rules: baseline format, leading digit {@code 1}-{@code 8},
     * non-identical digits, and non-consecutive run.
     */
    public static boolean isValid(String value) {
        if (!hasValidFormat(value)) {
            return false;
        }
        if (value.charAt(0) == '9') {
            return false;
        }
        return !hasSixIdenticalDigits(value) && !isConsecutiveRun(value);
    }

    private static boolean hasSixIdenticalDigits(String value) {
        char first = value.charAt(0);
        for (int i = 1; i < value.length(); i++) {
            if (value.charAt(i) != first) {
                return false;
            }
        }
        return true;
    }

    private static boolean isConsecutiveRun(String value) {
        int expectedStep = value.charAt(1) - value.charAt(0);
        if (expectedStep != 1 && expectedStep != -1) {
            return false;
        }
        for (int i = 2; i < value.length(); i++) {
            if (value.charAt(i) - value.charAt(i - 1) != expectedStep) {
                return false;
            }
        }
        return true;
    }
}
