package com.dosth.backend.repository;

import com.dosth.backend.entity.AdminCredential;
import java.time.OffsetDateTime;
import java.util.Optional;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface AdminCredentialRepository
        extends JpaRepository<AdminCredential, Long> {

    @Query("SELECT a FROM AdminCredential a WHERE a.username = :username AND a.deletedAt IS NULL")
    Optional<AdminCredential> findByUsername(@Param("username") String username);

    Optional<AdminCredential> findByUser_Id(Long userId);

    Optional<AdminCredential> findByUser_IdAndDeletedAtIsNull(Long userId);

    // Accept a new TOTP time-step during normal login.
    // Prevents reuse of an already accepted TOTP code.
    @Modifying(
        flushAutomatically = true,
        clearAutomatically = true
    )
    @Query("""
        UPDATE AdminCredential a
        SET a.lastTotpStep = :step,
            a.updatedAt = :updatedAt
        WHERE a.id = :id
          AND a.deletedAt IS NULL
          AND a.totpEnabled = TRUE
          AND (
              a.lastTotpStep IS NULL
              OR a.lastTotpStep < :step
          )
        """)
    int acceptTotpStepIfNew(
            @Param("id") Long id,
            @Param("step") Long step,
            @Param("updatedAt") OffsetDateTime updatedAt
    );

    // Store the pending encrypted secret only once during enrollment.
    @Modifying(
        flushAutomatically = true,
        clearAutomatically = true
    )
    @Query("""
        UPDATE AdminCredential a
        SET a.totpSecretEncrypted = :encryptedSecret,
            a.updatedAt = :updatedAt
        WHERE a.id = :id
          AND a.deletedAt IS NULL
          AND a.totpEnabled = FALSE
          AND a.totpSecretEncrypted IS NULL
        """)
    int storePendingTotpSecretIfAbsent(
            @Param("id") Long id,
            @Param("encryptedSecret") String encryptedSecret,
            @Param("updatedAt") OffsetDateTime updatedAt
    );

    // Activate TOTP only after successful authenticator-code verification.
    @Modifying(
        flushAutomatically = true,
        clearAutomatically = true
    )
    @Query("""
        UPDATE AdminCredential a
        SET a.totpEnabled = TRUE,
            a.lastTotpStep = :step,
            a.updatedAt = :updatedAt
        WHERE a.id = :id
          AND a.deletedAt IS NULL
          AND a.totpEnabled = FALSE
          AND a.totpSecretEncrypted = :encryptedSecret
        """)
    int activateTotpIfNotEnabled(
            @Param("id") Long id,
            @Param("encryptedSecret") String encryptedSecret,
            @Param("step") Long step,
            @Param("updatedAt") OffsetDateTime updatedAt
    );
}