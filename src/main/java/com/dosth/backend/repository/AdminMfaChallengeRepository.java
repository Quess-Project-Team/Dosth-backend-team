package com.dosth.backend.repository;

import com.dosth.backend.entity.AdminMfaChallenge;
import java.time.OffsetDateTime;
import java.util.Optional;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface AdminMfaChallengeRepository
        extends JpaRepository<AdminMfaChallenge, Long> {

    Optional<AdminMfaChallenge> findByChallengeHash(String challengeHash);

    @Modifying
    @Query("""
        UPDATE AdminMfaChallenge c
        SET c.consumedAt = :consumedAt
        WHERE c.id = :id
          AND c.consumedAt IS NULL
          AND c.expiresAt > :now
          AND c.attemptCount < 5
        """)
    int consumeIfValid(
            @Param("id") Long id,
            @Param("consumedAt") OffsetDateTime consumedAt,
            @Param("now") OffsetDateTime now
    );

    @Modifying
    @Query("""
        UPDATE AdminMfaChallenge c
        SET c.attemptCount = c.attemptCount + 1
        WHERE c.id = :id
          AND c.consumedAt IS NULL
          AND c.expiresAt > :now
          AND c.attemptCount < 5
        """)
    int incrementAttemptIfAllowed(
            @Param("id") Long id,
            @Param("now") OffsetDateTime now
    );

    @Modifying
    @Query("DELETE FROM AdminMfaChallenge c WHERE c.adminCredential.id = :credentialId AND c.consumedAt IS NULL")
    int deleteOpenChallengesByCredentialId(@Param("credentialId") Long credentialId);
}