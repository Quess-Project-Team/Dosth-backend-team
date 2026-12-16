package com.dosth.backend.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import jakarta.validation.constraints.Min;

public record AdminCreateCategoryRequest(
        @NotBlank(message = "Category name is required")
        @Size(min = 2, max = 120, message = "Category name must be between 2 and 120 characters")
        String name,

        String description,

        Boolean active,
        @Min(0) Integer displayOrder
) {
    public AdminCreateCategoryRequest(String name, String description, Boolean active) {
        this(name, description, active, null);
    }
}
