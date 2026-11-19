package com.dosth.backend.dto;

import jakarta.validation.constraints.Size;

public record AdminUpdateCategoryRequest(
        @Size(min = 2, max = 120, message = "Category name must be between 2 and 120 characters")
        String name,

        String description,

        Boolean active
) {
    public boolean hasUpdates() {
        return name != null || description != null || active != null;
    }
}
