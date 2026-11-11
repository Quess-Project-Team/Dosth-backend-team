
package com.dosth.backend.security;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Base64;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

@Service
public class TotpSecretEncryptionService {

    private static final String ALGORITHM = "AES/GCM/NoPadding";
    private static final String KEY_ALGORITHM = "AES";

    private static final int KEY_LENGTH = 32;
    private static final int NONCE_LENGTH = 12;
    private static final int TAG_LENGTH_BITS = 128;
    private static final int TAG_LENGTH_BYTES = TAG_LENGTH_BITS / 8;

    private final SecretKeySpec secretKey;
    private final SecureRandom secureRandom;

    public TotpSecretEncryptionService(
            @Value("${admin.totp-encryption-key}") String encodedKey) {

        if (encodedKey == null || encodedKey.isBlank()) {
            throw new IllegalStateException(
                    "TOTP encryption key is missing."
            );
        }

        final byte[] key;

        try {
            key = Base64.getDecoder().decode(encodedKey);
        } catch (IllegalArgumentException exception) {
            throw new IllegalStateException(
                    "TOTP encryption key must be valid Base64.",
                    exception
            );
        }

        if (key.length != KEY_LENGTH) {
            throw new IllegalStateException(
                    "TOTP encryption key must be exactly 32 bytes."
            );
        }

        this.secretKey = new SecretKeySpec(key, KEY_ALGORITHM);
        this.secureRandom = new SecureRandom();
    }

    // Encrypt the TOTP secret using AES-256-GCM.
    public String encrypt(String plaintext) {

        if (plaintext == null || plaintext.isBlank()) {
            throw new IllegalArgumentException(
                    "TOTP secret cannot be empty."
            );
        }

        try {
            byte[] nonce = new byte[NONCE_LENGTH];
            secureRandom.nextBytes(nonce);

            Cipher cipher = Cipher.getInstance(ALGORITHM);

            cipher.init(
                    Cipher.ENCRYPT_MODE,
                    secretKey,
                    new GCMParameterSpec(TAG_LENGTH_BITS, nonce)
            );

            byte[] ciphertext = cipher.doFinal(
                    plaintext.getBytes(StandardCharsets.UTF_8)
            );

            // Store nonce + ciphertext + authentication tag together.
            ByteBuffer buffer = ByteBuffer.allocate(
                    nonce.length + ciphertext.length
            );

            buffer.put(nonce);
            buffer.put(ciphertext);

            return Base64.getEncoder().encodeToString(buffer.array());

        } catch (Exception exception) {
            throw new IllegalStateException(
                    "Unable to encrypt TOTP secret.",
                    exception
            );
        }
    }

    // Decrypt the stored TOTP secret.
    public String decrypt(String encryptedValue) {

        if (encryptedValue == null || encryptedValue.isBlank()) {
            throw new IllegalArgumentException(
                    "Encrypted TOTP secret cannot be empty."
            );
        }

        try {
            byte[] decoded = Base64.getDecoder().decode(encryptedValue);

            // Minimum size = 12-byte nonce + 16-byte GCM tag.
            if (decoded.length < NONCE_LENGTH + TAG_LENGTH_BYTES) {
                throw new IllegalArgumentException(
                        "Invalid encrypted TOTP secret."
                );
            }

            ByteBuffer buffer = ByteBuffer.wrap(decoded);

            byte[] nonce = new byte[NONCE_LENGTH];
            buffer.get(nonce);

            byte[] ciphertext = new byte[buffer.remaining()];
            buffer.get(ciphertext);

            Cipher cipher = Cipher.getInstance(ALGORITHM);

            cipher.init(
                    Cipher.DECRYPT_MODE,
                    secretKey,
                    new GCMParameterSpec(TAG_LENGTH_BITS, nonce)
            );

            // GCM verifies the authentication tag during decryption.
            byte[] plaintext = cipher.doFinal(ciphertext);

            return new String(
                    plaintext,
                    StandardCharsets.UTF_8
            );

        } catch (Exception exception) {
            throw new IllegalStateException(
                    "Unable to decrypt TOTP secret. Verify the encryption key and stored data.",
                    exception
            );
        }
    }
}
