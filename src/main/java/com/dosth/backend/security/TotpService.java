
package com.dosth.backend.security;

import java.net.URLEncoder;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.Locale;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

import org.springframework.stereotype.Service;

@Service
public class TotpService {

    private static final String BASE32_ALPHABET =
            "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567";

    private static final int SECRET_BYTES = 20;
    private static final int CODE_DIGITS = 6;
    private static final int TIME_STEP_SECONDS = 30;
    private static final int ALLOWED_CLOCK_SKEW = 1;

    private final SecureRandom secureRandom = new SecureRandom();

    public String generateSecret() {
        byte[] secret = new byte[SECRET_BYTES];
        secureRandom.nextBytes(secret);
        return encodeBase32(secret);
    }

    public String generateOtpAuthUri(
            String issuer,
            String accountName,
            String secret
    ) {
        String label = issuer + ":" + accountName;

        return "otpauth://totp/"
                + urlEncode(label)
                + "?secret=" + secret
                + "&issuer=" + urlEncode(issuer)
                + "&algorithm=SHA1"
                + "&digits=" + CODE_DIGITS
                + "&period=" + TIME_STEP_SECONDS;
    }

    public boolean verifyCode(String secret, String submittedCode) {

        if (secret == null
                || submittedCode == null
                || !submittedCode.matches("\\d{6}")) {
            return false;
        }

        long currentStep =
                System.currentTimeMillis() / 1000 / TIME_STEP_SECONDS;

        for (int offset = -ALLOWED_CLOCK_SKEW;
                offset <= ALLOWED_CLOCK_SKEW;
                offset++) {

            String expectedCode = generateCode(secret, currentStep + offset);

            if (java.security.MessageDigest.isEqual(
                    expectedCode.getBytes(StandardCharsets.US_ASCII),
                    submittedCode.getBytes(StandardCharsets.US_ASCII))) {
                return true;
            }
        }

        return false;
    }

    public long getMatchingTimeStep(String secret, String submittedCode) {

        if (secret == null
                || submittedCode == null
                || !submittedCode.matches("\\d{6}")) {
            return -1;
        }

        long currentStep =
                System.currentTimeMillis() / 1000 / TIME_STEP_SECONDS;

        for (int offset = -ALLOWED_CLOCK_SKEW;
                offset <= ALLOWED_CLOCK_SKEW;
                offset++) {

            long step = currentStep + offset;

            if (step < 0) {
                continue;
            }

            String expectedCode = generateCode(secret, step);

            if (java.security.MessageDigest.isEqual(
                    expectedCode.getBytes(StandardCharsets.US_ASCII),
                    submittedCode.getBytes(StandardCharsets.US_ASCII))) {
                return step;
            }
        }

        return -1;
    }

    private String generateCode(String base32Secret, long timeStep) {

        try {
            byte[] key = decodeBase32(base32Secret);

            byte[] counter = ByteBuffer.allocate(Long.BYTES)
                    .putLong(timeStep)
                    .array();

            Mac mac = Mac.getInstance("HmacSHA1");
            mac.init(new SecretKeySpec(key, "HmacSHA1"));

            byte[] hash = mac.doFinal(counter);

            int offset = hash[hash.length - 1] & 0x0F;

            int binary =
                    ((hash[offset] & 0x7F) << 24)
                    | ((hash[offset + 1] & 0xFF) << 16)
                    | ((hash[offset + 2] & 0xFF) << 8)
                    | (hash[offset + 3] & 0xFF);

            int otp = binary % 1_000_000;

            return String.format(Locale.ROOT, "%06d", otp);

        } catch (GeneralSecurityException exception) {
            throw new IllegalStateException(
                    "Unable to generate TOTP code.", exception
            );
        }
    }

    private String encodeBase32(byte[] data) {

        StringBuilder result = new StringBuilder();
        int buffer = 0;
        int bitsLeft = 0;

        for (byte value : data) {
            buffer = (buffer << 8) | (value & 0xFF);
            bitsLeft += 8;

            while (bitsLeft >= 5) {
                result.append(
                        BASE32_ALPHABET.charAt(
                                (buffer >> (bitsLeft - 5)) & 0x1F
                        )
                );
                bitsLeft -= 5;
            }
        }

        if (bitsLeft > 0) {
            result.append(
                    BASE32_ALPHABET.charAt(
                            (buffer << (5 - bitsLeft)) & 0x1F
                    )
            );
        }

        return result.toString();
    }

    private byte[] decodeBase32(String value) {

        String normalized = value
                .replace("=", "")
                .replace(" ", "")
                .toUpperCase(Locale.ROOT);

        ByteBuffer output = ByteBuffer.allocate(
                normalized.length() * 5 / 8
        );

        int buffer = 0;
        int bitsLeft = 0;

        for (char character : normalized.toCharArray()) {

            int index = BASE32_ALPHABET.indexOf(character);

            if (index < 0) {
                throw new IllegalArgumentException(
                        "Invalid Base32 TOTP secret."
                );
            }

            buffer = (buffer << 5) | index;
            bitsLeft += 5;

            if (bitsLeft >= 8) {
                output.put((byte) (buffer >> (bitsLeft - 8)));
                bitsLeft -= 8;
            }
        }

        byte[] decoded = new byte[output.position()];
        output.flip();
        output.get(decoded);

        return decoded;
    }

    private String urlEncode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8)
                .replace("+", "%20");
    }
}
