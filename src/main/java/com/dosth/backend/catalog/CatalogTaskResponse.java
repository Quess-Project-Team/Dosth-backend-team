package com.dosth.backend.catalog;

import java.sql.ResultSet;
import java.sql.SQLException;

/** Admin task contract shared by independently publishable discovery and command branches. */
public record CatalogTaskResponse(long id, long categoryId, String name, String description,
        boolean active, String imageUrl, int displayOrder) {
    public static CatalogTaskResponse from(ResultSet row) throws SQLException {
        long id = row.getLong("id");
        return new CatalogTaskResponse(id, row.getLong("category_id"), row.getString("name"),
                row.getString("description"), row.getBoolean("active"),
                CatalogMediaUrls.task(id, row.getString("image_sha256")), row.getInt("display_order"));
    }
}
