package com.dosth.backend.dto;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.databind.JsonNode;
import jakarta.validation.constraints.AssertTrue;
import java.util.Set;

/** Restricts admin helper patch requests to non-media profile fields. */
public record HelperProfilePatchRequest(
        boolean fullNamePresent,
        String fullName
) {

    private static final Set<String> ALLOWED_FIELDS = Set.of("full_name");

    @JsonCreator(mode = JsonCreator.Mode.DELEGATING)
    public static HelperProfilePatchRequest fromJson(JsonNode body) {
        if (body == null || !body.isObject()) {
            throw new IllegalArgumentException("A JSON object is required");
        }
        body.fieldNames().forEachRemaining(field -> {
            if (!ALLOWED_FIELDS.contains(field)) {
                throw new IllegalArgumentException("Unsupported helper field: " + field);
            }
        });

        boolean hasName = body.has("full_name");
        if (!hasName) {
            throw new IllegalArgumentException("At least one editable field is required");
        }
        if (!body.get("full_name").isTextual()) {
            throw new IllegalArgumentException("full_name must be a string");
        }

        String name = body.get("full_name").asText().trim();
        return new HelperProfilePatchRequest(true, name);
    }

    @AssertTrue(message = "full_name must contain 1 to 150 non-whitespace characters")
    public boolean isFullNameValid() {
        return !fullNamePresent || (fullName != null && !fullName.isBlank()
                && fullName.length() <= 150);
    }
}
