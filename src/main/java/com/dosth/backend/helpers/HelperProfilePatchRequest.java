package com.dosth.backend.helpers;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.databind.JsonNode;
import jakarta.validation.constraints.AssertTrue;
import java.util.Set;

/** Presence flags distinguish an omitted field from an explicit null photo key. */
public record HelperProfilePatchRequest(
        boolean fullNamePresent,
        String fullName,
        boolean photoObjectKeyPresent,
        String photoObjectKey
) {

    private static final Set<String> ALLOWED_FIELDS = Set.of("full_name", "photo_object_key");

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
        boolean hasPhoto = body.has("photo_object_key");
        if (!hasName && !hasPhoto) {
            throw new IllegalArgumentException("At least one editable field is required");
        }
        if (hasName && !body.get("full_name").isTextual()) {
            throw new IllegalArgumentException("full_name must be a string");
        }
        if (hasPhoto && !body.get("photo_object_key").isTextual()
                && !body.get("photo_object_key").isNull()) {
            throw new IllegalArgumentException("photo_object_key must be a string or null");
        }

        String name = hasName ? body.get("full_name").asText().trim() : null;
        String photo = hasPhoto && !body.get("photo_object_key").isNull()
                ? body.get("photo_object_key").asText() : null;
        return new HelperProfilePatchRequest(hasName, name, hasPhoto, photo);
    }

    @AssertTrue(message = "full_name must contain 1 to 150 non-whitespace characters")
    public boolean isFullNameValid() {
        return !fullNamePresent || (fullName != null && !fullName.isBlank()
                && fullName.length() <= 150);
    }

    @AssertTrue(message = "photo_object_key must be null or contain 1 to 500 characters")
    public boolean isPhotoObjectKeyValid() {
        return !photoObjectKeyPresent || photoObjectKey == null
                || (!photoObjectKey.isBlank() && photoObjectKey.length() <= 500);
    }
}
