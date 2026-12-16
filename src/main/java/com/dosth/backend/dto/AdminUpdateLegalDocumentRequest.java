package com.dosth.backend.dto;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

public record AdminUpdateLegalDocumentRequest(
        @NotBlank(message = "Content is required")
        String content,

        @NotNull(message = "expectedVersion is required")
        @Min(value = 0, message = "expectedVersion must be greater than or equal to 0")
        Integer expectedVersion
) {
}
