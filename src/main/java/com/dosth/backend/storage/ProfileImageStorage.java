package com.dosth.backend.storage;

import java.io.InputStream;

/**
 * Storage abstraction for user profile pictures so local disk storage can be swapped
 * cleanly for object storage such as S3 without changing services or controllers.
 */
public interface ProfileImageStorage {

    enum OwnerRole {
        ADMIN("admins"),
        CUSTOMER("customers"),
        HELPER("helpers");

        private final String folder;

        OwnerRole(String folder) {
            this.folder = folder;
        }

        public String folder() {
            return folder;
        }
    }

    String newKey(OwnerRole role, long userId);

    void put(String key, byte[] bytes);

    InputStream open(String key, long expectedBytes, String expectedSha256);

    void delete(String key);

    boolean exists(String key);
}
