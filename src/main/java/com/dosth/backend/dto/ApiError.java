package com.dosth.backend.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.time.Instant;
import java.util.List;

public record ApiError(
    Instant timestamp,
    int status,
    String code,
    String message,
    String path,
    @JsonInclude(JsonInclude.Include.NON_NULL)
    List<ApiFieldError> fieldErrors
) {
    public ApiError(Instant timestamp, int status, String code, String message, String path) {
        this(timestamp, status, code, message, path, null);
    }
}
