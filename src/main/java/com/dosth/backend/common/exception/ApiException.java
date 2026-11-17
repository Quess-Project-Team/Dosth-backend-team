package com.dosth.backend.common.exception;

import com.dosth.backend.dto.ApiFieldError;
import java.util.List;
import org.springframework.http.HttpStatus;

public class ApiException extends RuntimeException {

    private final HttpStatus status;
    private final String code;
    private final List<ApiFieldError> fieldErrors;

    public ApiException(HttpStatus status, String code, String message, List<ApiFieldError> fieldErrors) {
        super(message);
        this.status = status;
        this.code = code;
        this.fieldErrors = fieldErrors != null ? List.copyOf(fieldErrors) : null;
    }

    public ApiException(HttpStatus status, String code, String message) {
        this(status, code, message, null);
    }

    public HttpStatus getStatus() {
        return status;
    }

    public String getCode() {
        return code;
    }

    public List<ApiFieldError> getFieldErrors() {
        return fieldErrors;
    }
}
