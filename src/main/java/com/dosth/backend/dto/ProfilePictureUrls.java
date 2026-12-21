package com.dosth.backend.dto;

import java.util.Locale;

/** Shared relative URL and cache-buster version formatting for profile pictures. */
public final class ProfilePictureUrls {

    private ProfilePictureUrls() {
    }

    public static String versionToken(String sha256) {
        if (sha256 == null) {
            return null;
        }
        String trimmed = sha256.trim().toLowerCase(Locale.ROOT);
        if (!trimmed.matches("[0-9a-f]{64}")) {
            return null;
        }
        return trimmed.substring(0, 16);
    }

    public static boolean matchesVersion(String requestedVersion, String storedSha256) {
        if (requestedVersion == null || requestedVersion.isBlank()) {
            return true;
        }
        String token = versionToken(storedSha256);
        if (token == null) {
            return false;
        }
        String normalized = requestedVersion.trim().toLowerCase(Locale.ROOT);
        return normalized.equals(token) || normalized.equals(storedSha256.trim().toLowerCase(Locale.ROOT));
    }

    public static String adminOwnPicture(String sha256) {
        String version = versionToken(sha256);
        return version == null ? null : "/api/v1/admin/auth/me/profile-picture?v=" + version;
    }

    public static String customerOwnPicture(String sha256) {
        String version = versionToken(sha256);
        return version == null ? null : "/api/v1/customers/me/profile-picture?v=" + version;
    }

    public static String helperOwnPicture(String sha256) {
        String version = versionToken(sha256);
        return version == null ? null : "/api/v1/helpers/me/profile-picture?v=" + version;
    }

    public static String publicHelperPicture(long helperId, String sha256) {
        String version = versionToken(sha256);
        if (helperId <= 0 || version == null) {
            return null;
        }
        return "/api/v1/public/helpers/" + helperId + "/profile-picture?v=" + version;
    }
}
