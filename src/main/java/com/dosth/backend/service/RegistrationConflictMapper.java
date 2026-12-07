package com.dosth.backend.service;

import com.dosth.backend.common.exception.ApiException;
import java.lang.reflect.Method;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;

public final class RegistrationConflictMapper {

    private static final Pattern CONSTRAINT_PATTERN =
            Pattern.compile("unique constraint \"([^\"]+)\"", Pattern.CASE_INSENSITIVE);

    private RegistrationConflictMapper() {
    }

    public static ApiException toApiException(DataIntegrityViolationException ex) {
        if (ex == null) {
            return null;
        }

        String constraint = extractConstraint(ex);
        if (constraint == null) {
            return null;
        }

        String normalized = constraint.toLowerCase(Locale.ROOT);
        if ("uq_user_credentials_username".equals(normalized)) {
            return new ApiException(HttpStatus.CONFLICT, "USERNAME_TAKEN", "Username is already taken");
        }
        if ("users_phone_key".equals(normalized) || "uq_users_phone".equals(normalized)) {
            return new ApiException(HttpStatus.CONFLICT, "PHONE_ALREADY_REGISTERED", "Phone number is already registered");
        }
        if ("uq_customer_profiles_email_lower".equals(normalized)) {
            return new ApiException(HttpStatus.CONFLICT, "EMAIL_ALREADY_REGISTERED", "Email address is already registered");
        }

        return null;
    }

    public static String extractConstraint(Throwable ex) {
        Throwable current = ex;
        while (current != null) {
            if ("org.postgresql.util.PSQLException".equals(current.getClass().getName())) {
                try {
                    Method getServerErrorMessage = current.getClass().getMethod("getServerErrorMessage");
                    Object serverError = getServerErrorMessage.invoke(current);
                    if (serverError != null) {
                        Method getConstraint = serverError.getClass().getMethod("getConstraint");
                        Object constraint = getConstraint.invoke(serverError);
                        if (constraint instanceof String s && !s.isBlank()) {
                            return s;
                        }
                    }
                } catch (ReflectiveOperationException ignored) {
                    // Fall back to message regex
                }
            }
            current = current.getCause();
        }

        current = ex;
        while (current != null) {
            if (current.getMessage() != null) {
                Matcher matcher = CONSTRAINT_PATTERN.matcher(current.getMessage());
                if (matcher.find()) {
                    return matcher.group(1);
                }
            }
            current = current.getCause();
        }

        return null;
    }
}
