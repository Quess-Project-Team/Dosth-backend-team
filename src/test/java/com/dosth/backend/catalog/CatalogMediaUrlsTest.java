package com.dosth.backend.catalog;

import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;

class CatalogMediaUrlsTest {
    @Test void absentImageHasNoUrl() {
        assertThat(CatalogMediaUrls.category(1, null)).isNull();
        assertThat(CatalogMediaUrls.task(1, null)).isNull();
    }
    @Test void versionIsNormalizedAndStorageIdentityNeverEscapes() {
        assertThat(CatalogMediaUrls.category(12, "A".repeat(64)))
                .isEqualTo("/api/v1/catalog-media/categories/12/image?v=" + "a".repeat(64));
        assertThat(CatalogMediaUrls.task(34, "b".repeat(64)))
                .isEqualTo("/api/v1/catalog-media/tasks/34/image?v=" + "b".repeat(64));
    }
    @Test void invalidPersistedMetadataCannotCreateAnArbitraryUrl() {
        assertThatThrownBy(() -> CatalogMediaUrls.task(0, "a".repeat(64))).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> CatalogMediaUrls.category(1, "../../kyc")).isInstanceOf(IllegalArgumentException.class);
    }
}
