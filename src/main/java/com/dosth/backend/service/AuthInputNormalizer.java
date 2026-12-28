package com.dosth.backend.service;

import com.dosth.backend.common.exception.ApiException;
import com.dosth.backend.dto.ApiFieldError;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;
import org.springframework.http.HttpStatus;

public final class AuthInputNormalizer {

    private static final Pattern USERNAME_PATTERN =
            Pattern.compile("^[A-Za-z][A-Za-z0-9_.]{3,29}$");

    private static final Pattern NAME_PATTERN =
            Pattern.compile("^[\\p{L}][\\p{L} .'-]{1,149}$");

    private static final Pattern PHONE_PATTERN =
            Pattern.compile("^\\+[1-9][0-9]{7,14}$");

    private static final Pattern INDIAN_10_DIGIT_PHONE =
            Pattern.compile("^[6-9][0-9]{9}$");

    private static final Pattern EMAIL_PATTERN =
            Pattern.compile("^[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}$");

    private static final Pattern PASSWORD_PATTERN =
            Pattern.compile("^(?=.*[a-z])(?=.*[A-Z])(?=.*[0-9])(?=.*[^A-Za-z0-9\\s])\\S{8,72}$");

    private AuthInputNormalizer() {
    }

    public static String normalizeUsername(String username) {
        if (username == null || username.isBlank() || !USERNAME_PATTERN.matcher(username).matches()) {
            throw new ApiException(
                HttpStatus.BAD_REQUEST,
                "VALIDATION_ERROR",
                "Request validation failed",
                List.of(new ApiFieldError(
                    "username",
                    "Username must be 4-30 characters, start with a letter and contain only letters, digits, underscore or dot"
                ))
            );
        }
        return username.trim().toLowerCase(Locale.ROOT);
    }

    public static String normalizeName(String name) {
        return normalizeName(name, "name");
    }

    public static String normalizeName(String name, String fieldName) {
        if (name == null || name.isBlank()) {
            throw new ApiException(
                HttpStatus.BAD_REQUEST,
                "VALIDATION_ERROR",
                "Request validation failed",
                List.of(new ApiFieldError(fieldName, "Name is required"))
            );
        }
        String collapsed = name.trim().replaceAll("\\s+", " ");
        if (!NAME_PATTERN.matcher(collapsed).matches()) {
            throw new ApiException(
                HttpStatus.BAD_REQUEST,
                "VALIDATION_ERROR",
                "Request validation failed",
                List.of(new ApiFieldError(
                    fieldName,
                    "Name must be 2-150 characters and contain only letters, spaces, dots, hyphens or apostrophes"
                ))
            );
        }
        return collapsed;
    }

    public static String normalizePhone(String phone) {
        if (phone == null || phone.isBlank()) {
            throw new ApiException(
                HttpStatus.BAD_REQUEST,
                "VALIDATION_ERROR",
                "Request validation failed",
                List.of(new ApiFieldError("phone", "Phone is required"))
            );
        }
        String cleaned = phone.replace(" ", "").replace("-", "");
        if (INDIAN_10_DIGIT_PHONE.matcher(cleaned).matches()) {
            cleaned = "+91" + cleaned;
        }
        if (!PHONE_PATTERN.matcher(cleaned).matches()) {
            throw new ApiException(
                HttpStatus.BAD_REQUEST,
                "VALIDATION_ERROR",
                "Request validation failed",
                List.of(new ApiFieldError("phone", "Invalid phone number format"))
            );
        }
        return cleaned;
    }

    public static String normalizeOptionalEmail(String email) {
        if (email == null || email.isBlank()) {
            return null;
        }
        return email.trim().toLowerCase(Locale.ROOT);
    }

    public static String normalizeEmail(String email) {
        if (email == null || email.isBlank()) {
            throw new ApiException(
                HttpStatus.BAD_REQUEST,
                "VALIDATION_ERROR",
                "Request validation failed",
                List.of(new ApiFieldError("email", "Email is required"))
            );
        }
        String normalized = email.trim().toLowerCase(Locale.ROOT);
        if (!EMAIL_PATTERN.matcher(normalized).matches()) {
            throw new ApiException(
                HttpStatus.BAD_REQUEST,
                "VALIDATION_ERROR",
                "Request validation failed",
                List.of(new ApiFieldError("email", "Invalid email address format"))
            );
        }
        return normalized;
    }

    public static void validatePassword(String password, String normalizedUsername) {
        validatePassword(password, normalizedUsername, "password");
    }

    public static void validatePassword(String password, String normalizedUsername, String fieldName) {
        if (password == null || password.isBlank() || !PASSWORD_PATTERN.matcher(password).matches()) {
            throw new ApiException(
                HttpStatus.BAD_REQUEST,
                "VALIDATION_ERROR",
                "Request validation failed",
                List.of(new ApiFieldError(
                    fieldName,
                    "Password must be 8-72 characters with at least one uppercase letter, one lowercase letter, one digit and one special character, and no spaces"
                ))
            );
        }
        byte[] bytes = password.getBytes(StandardCharsets.UTF_8);
        if (bytes.length > 72) {
            throw new ApiException(
                HttpStatus.BAD_REQUEST,
                "VALIDATION_ERROR",
                "Request validation failed",
                List.of(new ApiFieldError(fieldName, "Password exceeds maximum byte length of 72 bytes"))
            );
        }
        if (normalizedUsername != null && !normalizedUsername.isBlank()) {
            if (password.toLowerCase(Locale.ROOT).contains(normalizedUsername.toLowerCase(Locale.ROOT))) {
                throw new ApiException(
                    HttpStatus.BAD_REQUEST,
                    "VALIDATION_ERROR",
                    "Request validation failed",
                    List.of(new ApiFieldError(fieldName, "Password must not contain username"))
                );
            }
        }
    }

    /**
     * Validates request-only new password constraints before consulting DB state or consuming rate-limit budget.
     */
    public static void validateNewPasswordRequest(String newPassword, String currentPassword) {
        validatePassword(newPassword, null, "newPassword");
        if (currentPassword != null && newPassword.equals(currentPassword)) {
            throw new ApiException(
                HttpStatus.BAD_REQUEST,
                "VALIDATION_ERROR",
                "Request validation failed",
                List.of(new ApiFieldError("newPassword", "New password must differ from current password"))
            );
        }
    }
}
