package com.dosth.backend.service;

import com.dosth.backend.common.exception.ApiException;
import com.dosth.backend.entity.AdminCredential;
import com.dosth.backend.repository.AdminCredentialRepository;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Locale;
import java.util.regex.Pattern;

import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.dosth.backend.entity.User;
import com.dosth.backend.repository.UserRepository;
import com.dosth.backend.entity.UserRole;
import com.dosth.backend.entity.UserStatus;

/**
 * Service for one-time provisioning of initial Admin credentials.
 *
 * <p><strong>Username Policy:</strong></p>
 * <ul>
 *   <li>Usernames are trimmed of leading and trailing whitespace.</li>
 *   <li>Usernames are normalized to lowercase using {@link Locale#ROOT} to prevent
 *       casing-based impersonation attacks and ensure consistent lookup.</li>
 *   <li>Usernames must be between 3 and 100 characters in length and match
 *       the pattern {@code ^[a-z0-9._-]+$}.</li>
 * </ul>
 *
 * <p><strong>Password Policy:</strong></p>
 * <ul>
 *   <li>Passwords must not be null or blank.</li>
 *   <li>Passwords must be at least 8 characters in length.</li>
 *   <li>Passwords must strictly not exceed BCrypt's 72-byte UTF-8 limit. Passwords exceeding
 *       72 bytes are explicitly rejected rather than silently truncated.</li>
 *   <li>Passwords are hashed using BCrypt (strength 12) via {@link PasswordEncoder}.</li>
 *   <li>Plaintext passwords are never logged, stored, or persisted.</li>
 * </ul>
 */
@Service
public class AdminCredentialProvisioningService {

    private static final Pattern USERNAME_PATTERN = Pattern.compile("^[a-z0-9._-]+$");
    public static final int MIN_USERNAME_LENGTH = 3;
    public static final int MAX_USERNAME_LENGTH = 100;
    public static final int MIN_PASSWORD_LENGTH = 8;
    public static final int BCRYPT_MAX_BYTES = 72;

    private final UserRepository userRepository;
    private final AdminCredentialRepository credentialRepository;
    private final PasswordEncoder passwordEncoder;

    public AdminCredentialProvisioningService(
            UserRepository userRepository,
            AdminCredentialRepository credentialRepository,
            PasswordEncoder passwordEncoder
    ) {
        this.userRepository = userRepository;
        this.credentialRepository = credentialRepository;
        this.passwordEncoder = passwordEncoder;
    }

    /**
     * Transactionally provisions credentials for an existing Admin user.
     * Database constraint violations are allowed to propagate outside the transaction
     * boundary to ensure complete rollback and safe translation by callers.
     *
     * @param userId      the database primary key of the target user
     * @param rawUsername the desired admin username
     * @param rawPassword the initial admin password characters
     * @return the persisted AdminCredential entity
     * @throws IllegalArgumentException if inputs are invalid or target user does not exist
     * @throws IllegalStateException    if target user is inactive, not an admin, or credentials already exist
     */
    /**
     * Transactionally provisions credentials for an existing Admin user.
     * Database constraint violations are allowed to propagate outside the transaction
     * boundary to ensure complete rollback and safe translation by callers.
     *
     * @param userId      the database primary key of the target user
     * @param rawUsername the desired admin username
     * @param rawPassword the initial admin password characters
     * @return the persisted AdminCredential entity
     * @throws IllegalArgumentException if inputs are invalid or target user does not exist
     * @throws IllegalStateException    if target user is inactive, not an admin, or credentials already exist
     */
    @Transactional
    public AdminCredential provision(Long userId, String rawUsername, char[] rawPassword) {
        if (userId == null) {
            throw new IllegalArgumentException("Target User ID cannot be null");
        }

        String normalizedUsername = normalizeAndValidateUsername(rawUsername);
        validatePassword(rawPassword, normalizedUsername);

        // 1. Target user verification
        User user = userRepository.findById(userId)
                .orElseThrow(() -> new IllegalArgumentException("User ID not found: " + userId));

        // 2. Role and status validation
        if (user.getRole() != UserRole.ADMIN) {
            throw new IllegalStateException("Target user does not have ADMIN role: " + userId);
        }
        if (user.getStatus() != UserStatus.ACTIVE) {
            throw new IllegalStateException("Target user is not ACTIVE: " + userId);
        }

        // 3. Reject duplicate credentials for the same user (never overwrite or reset)
        if (credentialRepository.findByUser_Id(userId).isPresent()) {
            throw new IllegalStateException("Admin credentials already exist for user ID: " + userId);
        }

        // 4. Reject duplicate active username
        if (credentialRepository.findByUsername(normalizedUsername).isPresent()) {
            throw new IllegalStateException("Username is already taken: " + normalizedUsername);
        }

        // 5. BCrypt password hashing (strength 12)
        String passwordHash = passwordEncoder.encode(CharBuffer.wrap(rawPassword));

        // 6. Persist initial Admin credential with TOTP initially disabled
        AdminCredential credential = new AdminCredential(user, normalizedUsername, passwordHash);

        // Database constraint violations propagate outside the transaction to ensure complete rollback.
        return credentialRepository.save(credential);
    }

    /**
     * Normalizes and validates the username according to the documented username policy.
     */
    public String normalizeAndValidateUsername(String rawUsername) {
        if (rawUsername == null || rawUsername.isBlank()) {
            throw new IllegalArgumentException("Username cannot be blank");
        }

        String trimmed = rawUsername.trim();
        String normalized = trimmed.toLowerCase(Locale.ROOT);

        if (normalized.length() < MIN_USERNAME_LENGTH || normalized.length() > MAX_USERNAME_LENGTH) {
            throw new IllegalArgumentException(
                    "Username must be between " + MIN_USERNAME_LENGTH + " and " + MAX_USERNAME_LENGTH + " characters"
            );
        }

        if (!USERNAME_PATTERN.matcher(normalized).matches()) {
            throw new IllegalArgumentException(
                    "Username contains invalid characters. Only lowercase letters, digits, '.', '_' and '-' are allowed."
            );
        }

        return normalized;
    }

    /**
     * Validates raw password constraints, enforcing length, BCrypt's 72-byte UTF-8 limit,
     * and the strict character composition / username exclusion policy.
     * Temporary byte arrays are wiped immediately after measurement.
     */
    public void validatePassword(char[] rawPassword) {
        validatePassword(rawPassword, null);
    }

    public void validatePassword(char[] rawPassword, String normalizedUsername) {
        if (rawPassword == null || rawPassword.length == 0) {
            throw new IllegalArgumentException("Password cannot be blank");
        }

        if (rawPassword.length < MIN_PASSWORD_LENGTH) {
            throw new IllegalArgumentException(
                    "Password must be at least " + MIN_PASSWORD_LENGTH + " characters"
            );
        }

        // Enforce BCrypt 72-byte UTF-8 input limit without silent truncation
        ByteBuffer byteBuffer = StandardCharsets.UTF_8.encode(CharBuffer.wrap(rawPassword));
        int utf8ByteLength = byteBuffer.remaining();

        if (byteBuffer.hasArray()) {
            Arrays.fill(byteBuffer.array(), (byte) 0);
        }

        if (utf8ByteLength > BCRYPT_MAX_BYTES) {
            throw new IllegalArgumentException(
                    "Password exceeds BCrypt maximum length of " + BCRYPT_MAX_BYTES
                            + " UTF-8 bytes (actual: " + utf8ByteLength + " bytes)"
            );
        }

        try {
            AuthInputNormalizer.validatePassword(new String(rawPassword), normalizedUsername);
        } catch (ApiException ex) {
            String message = (ex.getFieldErrors() != null && !ex.getFieldErrors().isEmpty())
                    ? ex.getFieldErrors().get(0).message()
                    : ex.getMessage();
            throw new IllegalArgumentException(message);
        }
    }
}
