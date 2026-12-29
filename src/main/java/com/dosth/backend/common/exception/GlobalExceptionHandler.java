package com.dosth.backend.common.exception;

import com.dosth.backend.dto.ApiError;
import com.dosth.backend.dto.ApiFieldError;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.validation.FieldError;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.resource.NoResourceFoundException;
import org.springframework.validation.method.MethodValidationException;

import com.dosth.backend.security.LoginRateLimitExceededException;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.ConstraintViolationException;

@RestControllerAdvice
public class GlobalExceptionHandler {

    private static final Logger log =
            LoggerFactory.getLogger(GlobalExceptionHandler.class);

    private ResponseEntity<ApiError> buildError(
            HttpStatus status,
            String code,
            String message,
            HttpServletRequest request) {

        ApiError error = new ApiError(
            Instant.now(),
            status.value(),
            code,
            message,
            request.getRequestURI()
        );

        return ResponseEntity.status(status).body(error);
    }

    private ResponseEntity<ApiError> buildError(
            HttpStatus status,
            String code,
            String message,
            HttpServletRequest request,
            List<ApiFieldError> fieldErrors) {

        ApiError error = new ApiError(
            Instant.now(),
            status.value(),
            code,
            message,
            request.getRequestURI(),
            fieldErrors
        );

        return ResponseEntity.status(status).body(error);
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<ApiError> handleHttpMessageNotReadable(
            HttpMessageNotReadableException ex,
            HttpServletRequest request) {

        log.warn("Malformed request body for {}", request.getRequestURI());

        return buildError(
            HttpStatus.BAD_REQUEST,
            "MALFORMED_REQUEST",
            "Malformed request body",
            request
        );
    }

    @ExceptionHandler(HttpRequestMethodNotSupportedException.class)
    public ResponseEntity<ApiError> handleHttpRequestMethodNotSupported(
            HttpRequestMethodNotSupportedException ex,
            HttpServletRequest request) {

        return buildError(
            HttpStatus.METHOD_NOT_ALLOWED,
            "METHOD_NOT_ALLOWED",
            ex.getMessage() != null ? ex.getMessage() : "Request method not supported",
            request
        );
    }

    @ExceptionHandler(NoResourceFoundException.class)
    public ResponseEntity<ApiError> handleNoResourceFound(
            NoResourceFoundException ex,
            HttpServletRequest request) {

        return buildError(
            HttpStatus.NOT_FOUND,
            "NOT_FOUND",
            ex.getMessage() != null ? ex.getMessage() : "Resource not found",
            request
        );
    }

    @ExceptionHandler(LoginRateLimitExceededException.class)
    public ResponseEntity<ApiError> handleLoginRateLimitExceeded(
            LoginRateLimitExceededException ex,
            HttpServletRequest request) {

        ResponseEntity<ApiError> response = buildError(
            HttpStatus.TOO_MANY_REQUESTS,
            "TOO_MANY_REQUESTS",
            ex.getMessage() != null && !ex.getMessage().isBlank()
                ? ex.getMessage()
                : "Too many login attempts. Try again later.",
            request
        );

        return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS)
                .header(HttpHeaders.RETRY_AFTER, String.valueOf(ex.getRetryAfterSeconds()))
                .body(response.getBody());
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<ApiError> handleValidation(
            MethodArgumentNotValidException ex,
            HttpServletRequest request) {

        log.warn(
            "Request validation failed for {}: {}",
            request.getRequestURI(),
            ex.getBindingResult().getFieldErrors().stream()
                    .map(FieldError::getField)
                    .distinct()
                    .toList()
        );

        LinkedHashMap<String, String> fieldErrorMap = new LinkedHashMap<>();
        for (FieldError fe : ex.getBindingResult().getFieldErrors()) {
            fieldErrorMap.putIfAbsent(fe.getField(), fe.getDefaultMessage());
        }
        List<ApiFieldError> fieldErrors = fieldErrorMap.isEmpty()
                ? null
                : fieldErrorMap.entrySet().stream()
                        .map(entry -> new ApiFieldError(entry.getKey(), entry.getValue()))
                        .toList();

        return buildError(
            HttpStatus.BAD_REQUEST,
            "VALIDATION_ERROR",
            "Request validation failed",
            request,
            fieldErrors
        );
    }

    @ExceptionHandler(ApiException.class)
    public ResponseEntity<ApiError> handleApiException(
            ApiException ex,
            HttpServletRequest request) {

        return buildError(
            ex.getStatus(),
            ex.getCode(),
            ex.getMessage(),
            request,
            ex.getFieldErrors()
        );
    }

    @ExceptionHandler({
        MethodArgumentTypeMismatchException.class,
        MissingServletRequestParameterException.class,
        ConstraintViolationException.class,
        MethodValidationException.class
    })
    public ResponseEntity<ApiError> handleInvalidParameters(
            Exception ex,
            HttpServletRequest request) {

        log.warn("Invalid request parameters for {}", request.getRequestURI());

        return buildError(
            HttpStatus.BAD_REQUEST,
            "INVALID_PARAMETER",
            "One or more request parameters are invalid",
            request
        );
    }

    // Preserve the HTTP status thrown by the service layer
    @ExceptionHandler(ResponseStatusException.class)
    public ResponseEntity<ApiError> handleResponseStatus(
            ResponseStatusException ex,
            HttpServletRequest request) {

        HttpStatus status = HttpStatus.valueOf(
                ex.getStatusCode().value()
        );

        String message = ex.getReason() != null
                ? ex.getReason()
                : "Request failed";

        return buildError(
            status,
            status == HttpStatus.UNAUTHORIZED
                    ? "AUTHENTICATION_FAILED"
                    : "REQUEST_FAILED",
            message,
            request
        );
    }

    // Handle unexpected exceptions
    @ExceptionHandler(Exception.class)
    public ResponseEntity<ApiError> handleGeneral(
            Exception ex,
            HttpServletRequest request) {

        log.error(
            "Unhandled exception while processing {}",
            request.getRequestURI(),
            ex
        );

        return buildError(
            HttpStatus.INTERNAL_SERVER_ERROR,
            "INTERNAL_ERROR",
            "An unexpected error occurred",
            request
        );
    }
}
