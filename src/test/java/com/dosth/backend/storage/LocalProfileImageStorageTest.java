package com.dosth.backend.storage;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.dosth.backend.common.exception.ApiException;
import com.dosth.backend.config.ProfileStorageProperties;
import com.dosth.backend.storage.ProfileImageStorage.OwnerRole;
import com.dosth.backend.validation.ProfileImageValidator;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.http.HttpStatus;

class LocalProfileImageStorageTest {

    @TempDir
    Path temp;

    private Path storageTemp;
    private ProfileStorageProperties properties;
    private LocalProfileImageStorage storage;

    @BeforeEach
    void setUp() throws Exception {
        storageTemp = Files.createTempDirectory(Path.of(System.getProperty("user.dir"), "target"), "profile-storage-test-");
        properties = new ProfileStorageProperties();
        properties.setRoot(storageTemp.resolve("profile-pictures").toString());
        storage = new LocalProfileImageStorage(properties);
    }

    @AfterEach
    void cleanup() throws Exception {
        if (storageTemp != null && Files.exists(storageTemp)) {
            try (var paths = Files.walk(storageTemp)) {
                for (Path p : paths.sorted(Comparator.reverseOrder()).toList()) {
                    Files.deleteIfExists(p);
                }
            }
        }
    }

    @Test
    void putsReadsReplacesAndDeletesAcrossRolesOnCurrentOs() throws Exception {
        byte[] sampleA = new byte[] {1, 2, 3, 4, 5};
        String shaA = ProfileImageValidator.sha256(sampleA);
        String keyA = storage.newKey(OwnerRole.ADMIN, 10L);
        assertThat(keyA).matches("admins/10/[a-f0-9]{32}\\.png");

        storage.put(keyA, sampleA);
        assertThat(storage.exists(keyA)).isTrue();
        try (var stream = storage.open(keyA, sampleA.length, shaA)) {
            assertThat(stream.readAllBytes()).isEqualTo(sampleA);
        }

        // Hash mismatch fails integrity check.
        assertThatThrownBy(() -> storage.open(keyA, sampleA.length, "0".repeat(64)))
                .isInstanceOfSatisfying(ApiException.class, ex ->
                        assertThat(ex.getStatus()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE));

        // Replace deletes old object cleanly; missing open throws 404.
        byte[] sampleB = new byte[] {9, 8, 7, 6};
        String shaB = ProfileImageValidator.sha256(sampleB);
        String keyB = storage.newKey(OwnerRole.CUSTOMER, 20L);
        storage.put(keyB, sampleB);
        storage.delete(keyA);

        assertThat(storage.exists(keyA)).isFalse();
        assertThat(storage.exists(keyB)).isTrue();
        try (var stream = storage.open(keyB, sampleB.length, shaB)) {
            assertThat(stream.readAllBytes()).isEqualTo(sampleB);
        }
        assertThatThrownBy(() -> storage.open(keyA, sampleA.length, shaA))
                .isInstanceOfSatisfying(ApiException.class, ex ->
                        assertThat(ex.getStatus()).isEqualTo(HttpStatus.NOT_FOUND));

        storage.delete(keyB);
        assertThat(storage.exists(keyB)).isFalse();
    }

    @Test
    void rejectsTraversalDriveStreamsAndPublicRootsWithoutLeakingPaths() {
        for (String badKey : new String[] {
            "../secret",
            "C:/secret",
            "admins/1/../../secret.png",
            "//server/share/a.png",
            "helpers/1/abc.jpg",
            "helpers/1/a.png:stream"
        }) {
            assertThatThrownBy(() -> storage.put(badKey, new byte[] {1}))
                    .hasMessageNotContaining(storageTemp.toString())
                    .hasMessageNotContaining(temp.toString());
            assertThat(storage.exists(badKey)).isFalse();
        }

        properties.setRoot(temp.resolve("public/profile-pictures").toString());
        assertThatThrownBy(() -> new LocalProfileImageStorage(properties))
                .isInstanceOf(IllegalStateException.class);

        properties.setRoot(Path.of("").toAbsolutePath().toString());
        assertThatThrownBy(() -> new LocalProfileImageStorage(properties))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void refusesOverwritingExistingObjectKey() {
        String key = storage.newKey(OwnerRole.HELPER, 30L);
        storage.put(key, new byte[] {1, 2});
        assertThatThrownBy(() -> storage.put(key, new byte[] {3, 4}))
                .isInstanceOfSatisfying(ApiException.class, ex ->
                        assertThat(ex.getStatus()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE));
    }
}
