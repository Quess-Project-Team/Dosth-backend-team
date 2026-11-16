
package com.dosth.backend.service;

import com.dosth.backend.entity.AdminCredential;
import com.dosth.backend.entity.AdminMfaChallenge;
import com.dosth.backend.repository.AdminMfaChallengeRepository;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.Base64;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
public class AdminMfaChallengeService {

    private static final SecureRandom SECURE_RANDOM = new SecureRandom();

    private static final Duration LOGIN_CHALLENGE_TTL =
            Duration.ofMinutes(5);

    private static final Duration ENROLLMENT_CHALLENGE_TTL =
            Duration.ofMinutes(10);

    private final AdminMfaChallengeRepository challengeRepository;

    public AdminMfaChallengeService(
            AdminMfaChallengeRepository challengeRepository
    ) {
        this.challengeRepository = challengeRepository;
    }

    // Generate and store a hashed MFA challenge.
    @Transactional
    public String issueChallenge(
            AdminCredential credential,
            String purpose
    ) {
        Duration ttl = switch (purpose) {
            case "LOGIN" -> LOGIN_CHALLENGE_TTL;
            case "ENROLLMENT" -> ENROLLMENT_CHALLENGE_TTL;
            default -> throw new IllegalArgumentException(
                    "Invalid MFA challenge purpose"
            );
        };

        byte[] randomBytes = new byte[32];
        SECURE_RANDOM.nextBytes(randomBytes);

        String rawChallenge = Base64.getUrlEncoder()
                .withoutPadding()
                .encodeToString(randomBytes);

        String challengeHash = hashChallenge(rawChallenge);

        AdminMfaChallenge challenge = new AdminMfaChallenge(
                credential,
                challengeHash,
                purpose,
                OffsetDateTime.now().plus(ttl)
        );

        challengeRepository.save(challenge);

        return rawChallenge;
    }

    // Find a valid, unconsumed challenge.
    @Transactional(readOnly = true)
    public AdminMfaChallenge findValidChallenge(
            String rawChallenge,
            String expectedPurpose
    ) {
        if (rawChallenge == null || rawChallenge.isBlank()) {
            return null;
        }

        String hash = hashChallenge(rawChallenge);

        return challengeRepository.findByChallengeHash(hash)
                .filter(challenge ->
                        challenge.getPurpose().equals(expectedPurpose)
                )
                .filter(challenge ->
                        challenge.getConsumedAt() == null
                )
                .filter(challenge ->
                        challenge.getExpiresAt().isAfter(
                                OffsetDateTime.now()
                        )
                )
                .filter(challenge ->
                        challenge.getAttemptCount() < 5
                )
                .orElse(null);
    }

    // Consume a challenge atomically.
    @Transactional
    public boolean consumeChallenge(Long challengeId) {
        OffsetDateTime now = OffsetDateTime.now();

        return challengeRepository.consumeIfValid(
                challengeId,
                now,
                now
        ) == 1;
    }

    // Record failed attempts in an independent transaction.
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public boolean recordFailedAttempt(Long challengeId) {

        return challengeRepository.incrementAttemptIfAllowed(
                challengeId,
                OffsetDateTime.now()
        ) == 1;
    }

    // Hash the raw challenge using SHA-256.
    private String hashChallenge(String rawChallenge) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");

            byte[] hash = digest.digest(
                    rawChallenge.getBytes(StandardCharsets.UTF_8)
            );

            return java.util.HexFormat.of().formatHex(hash);

        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException(
                    "SHA-256 algorithm is unavailable",
                    exception
            );
        }
    }
}
