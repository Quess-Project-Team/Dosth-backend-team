package com.dosth.backend.storage;

import com.dosth.backend.common.exception.ApiException;
import com.dosth.backend.config.ProfileStorageProperties;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.AclEntry;
import java.nio.file.attribute.AclEntryPermission;
import java.nio.file.attribute.AclEntryType;
import java.nio.file.attribute.AclFileAttributeView;
import java.nio.file.attribute.PosixFileAttributeView;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.EnumSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

/**
 * Cross-platform local filesystem implementation of {@link ProfileImageStorage}.
 * Uses POSIX permissions with Windows ACL fallback and symlink checks along every segment.
 */
@Component
@ConditionalOnProperty(name = "profile.storage.provider", havingValue = "local", matchIfMissing = true)
public class LocalProfileImageStorage implements ProfileImageStorage {

    private static final Pattern KEY = Pattern.compile(
            "(admins|customers|helpers)/[1-9][0-9]*/[a-f0-9]{32}\\.png"
    );

    private final Path root;
    private final long maxFileBytes;

    public LocalProfileImageStorage(ProfileStorageProperties properties) {
        this.maxFileBytes = properties.getMaxFileBytes();
        try {
            Path configured = Path.of(properties.getRoot()).toAbsolutePath().normalize();
            Path working = Path.of("").toAbsolutePath().normalize();
            if (configured.equals(configured.getRoot())
                    || working.startsWith(configured)
                    || configured.startsWith(working.resolve("src"))
                    || configured.startsWith(working.resolve("target/classes"))
                    || configured.startsWith(working.resolve("target/test-classes"))) {
                throw new IOException("Unsafe profile storage root");
            }
            for (Path part : configured) {
                if (Set.of("static", "public", "webapp").contains(part.toString().toLowerCase(Locale.ROOT))) {
                    throw new IOException("Profile storage must stay outside public web roots");
                }
            }
            createPrivateDirectories(configured);
            root = configured.toRealPath();
            if (!root.equals(configured)) {
                throw new IOException("Profile storage root must resolve directly");
            }
            privatePermissions(root);
        } catch (Exception e) {
            throw new IllegalStateException("Cannot initialize profile picture storage", e);
        }
    }

    @Override
    public String newKey(OwnerRole role, long userId) {
        if (role == null || userId <= 0) {
            throw new IllegalArgumentException("Valid role and positive userId are required");
        }
        return role.folder() + "/" + userId + "/" + UUID.randomUUID().toString().replace("-", "") + ".png";
    }

    @Override
    public void put(String key, byte[] bytes) {
        if (bytes == null || bytes.length == 0) {
            throw new IllegalArgumentException("Image bytes must not be empty");
        }
        try {
            Path path = resolve(key);
            createPrivateDirectories(path.getParent());
            try (OutputStream output = Files.newOutputStream(
                    path,
                    StandardOpenOption.CREATE_NEW,
                    StandardOpenOption.WRITE,
                    LinkOption.NOFOLLOW_LINKS
            )) {
                privatePermissions(path);
                output.write(bytes);
            }
        } catch (ApiException e) {
            throw e;
        } catch (Exception e) {
            throw storageUnavailable();
        }
    }

    @Override
    public InputStream open(String key, long expectedBytes, String expectedSha256) {
        try {
            Path path = resolve(key);
            if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) {
                throw notFound();
            }
            if (expectedBytes < 1 || expectedBytes > maxFileBytes || expectedSha256 == null) {
                throw storageUnavailable();
            }
            try (InputStream in = Files.newInputStream(path, LinkOption.NOFOLLOW_LINKS)) {
                if (Files.size(path) != expectedBytes) {
                    throw storageUnavailable();
                }
                byte[] bytes = in.readNBytes((int) expectedBytes + 1);
                if (bytes.length != expectedBytes || !sha256(bytes).equalsIgnoreCase(expectedSha256.trim())) {
                    throw storageUnavailable();
                }
                return new ByteArrayInputStream(bytes);
            }
        } catch (ApiException e) {
            throw e;
        } catch (NoSuchFileException e) {
            throw notFound();
        } catch (Exception e) {
            throw storageUnavailable();
        }
    }

    @Override
    public void delete(String key) {
        try {
            Path path = resolve(key);
            Files.deleteIfExists(path);
        } catch (ApiException e) {
            throw e;
        } catch (Exception e) {
            throw storageUnavailable();
        }
    }

    @Override
    public boolean exists(String key) {
        try {
            Path path = resolve(key);
            return Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS);
        } catch (Exception e) {
            return false;
        }
    }

    private Path resolve(String key) throws IOException {
        if (key == null || !KEY.matcher(key).matches()) {
            throw notFound();
        }
        Path path = root.resolve(key).normalize();
        if (!path.startsWith(root)) {
            throw notFound();
        }
        Path current = root;
        for (Path part : root.relativize(path)) {
            current = current.resolve(part);
            if (Files.exists(current, LinkOption.NOFOLLOW_LINKS)
                    && (Files.isSymbolicLink(current) || !current.toRealPath().equals(current))) {
                throw new IOException("Symbolic links are not permitted in profile storage");
            }
        }
        if (!root.toRealPath().equals(root)) {
            throw new IOException("Storage root path mismatch");
        }
        return path;
    }

    private static void createPrivateDirectories(Path directory) throws IOException {
        if (Files.exists(directory, LinkOption.NOFOLLOW_LINKS)) {
            if (Files.isSymbolicLink(directory)
                    || !Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS)
                    || !directory.toRealPath().equals(directory)) {
                throw new IOException("Invalid storage directory");
            }
            return;
        }
        Path parent = directory.getParent();
        if (parent != null) {
            createPrivateDirectories(parent);
        }
        try {
            Files.createDirectory(directory);
        } catch (FileAlreadyExistsException ignored) {
            // Another concurrent writer created the directory cleanly.
        }
        if (!directory.toRealPath().equals(directory)) {
            throw new IOException("Created directory does not resolve directly");
        }
        privatePermissions(directory);
    }

    private static void privatePermissions(Path path) throws IOException {
        var posix = Files.getFileAttributeView(path, PosixFileAttributeView.class, LinkOption.NOFOLLOW_LINKS);
        if (posix != null) {
            Files.setPosixFilePermissions(
                    path,
                    PosixFilePermissions.fromString(Files.isDirectory(path) ? "rwx------" : "rw-------")
            );
            return;
        }
        var acl = Files.getFileAttributeView(path, AclFileAttributeView.class, LinkOption.NOFOLLOW_LINKS);
        if (acl == null) {
            throw new IOException("Neither POSIX nor ACL file attributes are supported");
        }
        var entry = AclEntry.newBuilder()
                .setType(AclEntryType.ALLOW)
                .setPrincipal(Files.getOwner(path))
                .setPermissions(EnumSet.allOf(AclEntryPermission.class))
                .build();
        acl.setAcl(List.of(entry));
    }

    private static String sha256(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }

    private static ApiException notFound() {
        return new ApiException(HttpStatus.NOT_FOUND, "PROFILE_PICTURE_NOT_FOUND", "Profile picture not found");
    }

    private static ApiException storageUnavailable() {
        return new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "PROFILE_STORAGE_UNAVAILABLE", "Profile picture storage is temporarily unavailable");
    }
}
