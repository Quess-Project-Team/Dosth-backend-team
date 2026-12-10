package com.dosth.backend.validation;

import com.dosth.backend.common.exception.ApiException;
import com.dosth.backend.dto.ApiFieldError;
import java.util.List;
import java.util.regex.Pattern;
import org.springframework.http.HttpStatus;

/**
 * Reusable Customer-name contract, currently invoked only by Admin Customer updates.
 *
 * <p>Callers preserve their own PATCH omission/null semantics and invoke {@link #normalize}
 * only for a supplied name. The result starts with a Unicode letter and contains at least
 * two code points. Unicode letters/combining marks, spaces, dots, straight/curly apostrophes,
 * hyphen-minus, U+2010/U+2011 hyphens and middle dots follow the approved name policy.
 * Space runs collapse to one ASCII space; Unicode spelling is otherwise preserved.
 * ISO controls, numbers and other symbols are rejected without echoing submitted values.
 *
 * <p>The existing Admin DTO's 150 UTF-16-unit input limit is retained, including for direct
 * service calls. Invalid supplied values produce a 400 VALIDATION_ERROR for fullName.
 * This utility has no persistence effects. Self-service, registration and Helper KYC
 * integration are separate work; none of those callers is changed here.
 */
public final class CustomerNameValidator {
    private static final int MAX_LENGTH = 150;
    private static final Pattern CHARACTERS =
            Pattern.compile("^[\\p{L}\\p{M} .'\u2019\\-\u2010\u2011\u00b7]+$");
    private static final Pattern SPACE_RUN = Pattern.compile("[\\p{Zs}\\s]+");

    private CustomerNameValidator() {
    }

    public static String normalize(String value) {
        if (value == null || value.isBlank()) {
            throw invalid("Full name must not be blank");
        }
        if (value.length() > MAX_LENGTH || value.codePoints().anyMatch(Character::isISOControl)) {
            throw invalid("Full name must be at most 150 characters and contain no control characters");
        }
        String normalized = SPACE_RUN.matcher(value).replaceAll(" ").trim();
        if (normalized.isEmpty()) {
            throw invalid("Full name must not be blank");
        }
        if (normalized.codePointCount(0, normalized.length()) < 2
                || !Character.isLetter(normalized.codePointAt(0))
                || !CHARACTERS.matcher(normalized).matches()) {
            throw invalid("Full name must start with a letter and contain at least two characters using only letters, combining marks, spaces, dots, hyphens, apostrophes or middle dots");
        }
        return normalized;
    }

    private static ApiException invalid(String message) {
        return new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", "Request validation failed",
                List.of(new ApiFieldError("fullName", message)));
    }
}
