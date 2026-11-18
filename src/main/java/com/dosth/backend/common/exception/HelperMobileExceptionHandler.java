package com.dosth.backend.common.exception;

import com.dosth.backend.Controller.HelperMobileController;
import com.dosth.backend.Controller.HelperCalculatedEarningsController;
import com.dosth.backend.Controller.HelperWorkflowController;
import com.dosth.backend.Controller.HelperReviewsController;
import com.dosth.backend.dto.ApiError;
import com.dosth.backend.dto.ApiFieldError;
import jakarta.servlet.http.HttpServletRequest;
import java.time.Instant;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.http.converter.HttpMessageNotReadableException;

@Order(Ordered.HIGHEST_PRECEDENCE)
@RestControllerAdvice(assignableTypes = {HelperMobileController.class, HelperCalculatedEarningsController.class, HelperWorkflowController.class, HelperReviewsController.class,com.dosth.backend.Controller.HelperEarningsController.class,com.dosth.backend.Controller.BookingBillController.class})
public class HelperMobileExceptionHandler {
    private static final Logger log = LoggerFactory.getLogger(HelperMobileExceptionHandler.class);

    @ExceptionHandler(Exception.class)
    public ResponseEntity<ApiError> handle(Exception error, HttpServletRequest request) {
        for (Throwable cause = error; cause != null; cause = cause.getCause()) {
            if(cause instanceof com.dosth.backend.service.HelperJobOtpGuard.RateLimited limited){
                var result=response(limited.getStatus(),limited.getCode(),limited.getMessage(),null,request);
                return ResponseEntity.status(result.getStatusCode()).headers(result.getHeaders()).header("Retry-After",Integer.toString(limited.retryAfterSeconds())).body(result.getBody());
            }
            if (cause instanceof ApiException api) return response(api.getStatus(), api.getCode(), api.getMessage(), api.getFieldErrors(), request);
        }
        if (error instanceof MethodArgumentNotValidException invalid) {
            return response(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", "Request validation failed",
                    invalid.getBindingResult().getFieldErrors().stream()
                            .map(f -> new ApiFieldError(f.getField(), f.getDefaultMessage())).distinct().toList(), request);
        }
        if (error instanceof HttpMessageNotReadableException || error instanceof MethodArgumentTypeMismatchException
                || error instanceof MissingServletRequestParameterException) {
            return response(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", "Check the request fields and parameters", null, request);
        }
        if (error instanceof HttpRequestMethodNotSupportedException) return response(HttpStatus.METHOD_NOT_ALLOWED, "METHOD_NOT_ALLOWED", "Method not allowed", null, request);
        if (error instanceof HttpMediaTypeNotSupportedException) return response(HttpStatus.UNSUPPORTED_MEDIA_TYPE, "UNSUPPORTED_MEDIA_TYPE", "Use application/json", null, request);
        if (error instanceof DataAccessException) return response(HttpStatus.SERVICE_UNAVAILABLE, "HELPER_DATA_UNAVAILABLE", "Helper data is temporarily unavailable", null, request);
        log.error("Helper mobile request failed ({})", error.getClass().getSimpleName());
        return response(HttpStatus.INTERNAL_SERVER_ERROR, "INTERNAL_ERROR", "Helper request could not be completed", null, request);
    }

    private ResponseEntity<ApiError> response(HttpStatus status, String code, String message,
            List<ApiFieldError> fields, HttpServletRequest request) {
        return ResponseEntity.status(status).header("Cache-Control", "no-store")
                .body(new ApiError(Instant.now(), status.value(), code, message, request.getRequestURI(), fields));
    }
}
