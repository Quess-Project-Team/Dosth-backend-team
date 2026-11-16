package com.dosth.backend.dto;

import com.fasterxml.jackson.annotation.JsonInclude;

@JsonInclude(JsonInclude.Include.NON_NULL)
public record UserSummaryResponse(
    Long userId,
    String username,
    String role,
    String name,
    String phone,
    String email,
    String approvalStatus
) {}
