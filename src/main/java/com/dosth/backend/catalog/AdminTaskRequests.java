package com.dosth.backend.catalog;

import jakarta.validation.constraints.*;

public final class AdminTaskRequests {
    private AdminTaskRequests() {}
    public record Create(@NotBlank @Size(max=150) String name, @Size(max=4000) String description,
                         Boolean active, @Min(0) Integer displayOrder) {}
    public record Update(@Size(max=150) String name, @Size(max=4000) String description,
                         Boolean active, @Min(0) Integer displayOrder) {
        public boolean hasUpdates() { return name!=null||description!=null||active!=null||displayOrder!=null; }
    }
}
