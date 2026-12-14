package com.dosth.backend.repository;

import com.dosth.backend.entity.RefreshToken;
import java.time.OffsetDateTime;
import java.util.Optional;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface RefreshTokenRepository
        extends JpaRepository<RefreshToken, Long> {

    Optional<RefreshToken> findByTokenHash(String tokenHash);

    @Modifying
    @Query("""
        UPDATE RefreshToken r
        SET r.revokedAt = :revokedAt
        WHERE r.id = :id
          AND r.revokedAt IS NULL
          AND r.expiresAt > :now
        """)
    int revokeIfActive(
            @Param("id") Long id,
            @Param("revokedAt") OffsetDateTime revokedAt,
            @Param("now") OffsetDateTime now
    );

    @Modifying
    @Query("""
        UPDATE RefreshToken r
        SET r.revokedAt = :revokedAt
        WHERE r.user.id = :userId
          AND r.revokedAt IS NULL
        """)
    int revokeAllActiveByUserId(
            @Param("userId") Long userId,
            @Param("revokedAt") OffsetDateTime revokedAt
    );
}