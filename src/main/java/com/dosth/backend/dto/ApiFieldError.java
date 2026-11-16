package com.dosth.backend.dto;

public record ApiFieldError(
    String field,
    String message
) {}
