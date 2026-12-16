package com.dosth.backend.catalog;

import java.util.Locale;

/** Shared relative URL contract; independent of storage, controllers and Customer DTOs. */
public final class CatalogMediaUrls {
    private CatalogMediaUrls() {}

    public static String category(long id, String sha256) { return url("categories", id, sha256); }
    public static String task(long id, String sha256) { return url("tasks", id, sha256); }

    private static String url(String kind, long id, String sha256) {
        if (sha256 == null) return null;
        if (id <= 0 || !sha256.matches("[0-9a-fA-F]{64}")) {
            throw new IllegalArgumentException("Valid catalog identity and SHA-256 metadata required");
        }
        return "/api/v1/catalog-media/" + kind + "/" + id + "/image?v=" + sha256.toLowerCase(Locale.ROOT);
    }
}
