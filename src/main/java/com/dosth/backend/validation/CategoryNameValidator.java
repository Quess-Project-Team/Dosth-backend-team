package com.dosth.backend.validation;

import com.dosth.backend.common.exception.ApiException;
import com.dosth.backend.dto.ApiFieldError;
import java.util.List;
import java.util.regex.Pattern;
import org.springframework.http.HttpStatus;

/**
 * Centralized validator and normalizer for service category names.
 */
public final class CategoryNameValidator {

    private static final int MIN_LENGTH = 2;
    private static final int MAX_LENGTH = 120;
    private static final Pattern WHITESPACE_RUN_PATTERN = Pattern.compile("[\\p{Zs}\\s]+");

    private CategoryNameValidator() {
    }

    /**
     * Trims, collapses internal whitespace, and validates a category name.
     *
     * @param value raw category name input
     * @return normalized category name
     * @throws ApiException with HTTP 400 and field-level error details if invalid
     */
    public static String normalize(String value) {
        if (value == null) {
            throw validationError("Category name is required");
        }
        if (value.codePoints().anyMatch(Character::isISOControl)) {
            throw validationError("Category name contains invalid characters");
        }

        String normalized = WHITESPACE_RUN_PATTERN.matcher(value).replaceAll(" ").trim();
        if (normalized.isEmpty()) {
            throw validationError("Category name is required");
        }
        if (normalized.length() < MIN_LENGTH || normalized.length() > MAX_LENGTH) {
            throw validationError("Category name must be between 2 and 120 characters");
        }
        if (normalized.codePoints().noneMatch(Character::isLetter)) {
            throw validationError("Category name must contain at least one valid alphabetic character.");
        }

        return normalized;
    }

    private static ApiException validationError(String message) {
        return new ApiException(
                HttpStatus.BAD_REQUEST,
                "VALIDATION_ERROR",
                "Request validation failed",
                List.of(new ApiFieldError("name", message))
        );
    }
}
