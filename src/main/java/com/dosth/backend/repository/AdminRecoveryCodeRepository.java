package com.dosth.backend.repository;

import com.dosth.backend.entity.AdminRecoveryCode;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface AdminRecoveryCodeRepository
        extends JpaRepository<AdminRecoveryCode, Long> {

    boolean existsByAdminCredential_Id(Long credentialId);

    List<AdminRecoveryCode> findByAdminCredential_IdAndUsedAtIsNull(
            Long credentialId
    );

    Optional<AdminRecoveryCode> findByAdminCredential_IdAndCodeHashAndUsedAtIsNull(
            Long credentialId,
            String codeHash
    );

    @Modifying
    @Query("""
        UPDATE AdminRecoveryCode r
        SET r.usedAt = :usedAt
        WHERE r.id = :id
          AND r.adminCredential.id = :credentialId
          AND r.usedAt IS NULL
        """)
    int consumeIfUnused(
            @Param("id") Long id,
            @Param("credentialId") Long credentialId,
            @Param("usedAt") OffsetDateTime usedAt
    );
}
