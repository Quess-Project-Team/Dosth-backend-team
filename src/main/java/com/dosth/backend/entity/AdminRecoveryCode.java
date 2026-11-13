package com.dosth.backend.entity;

import java.time.OffsetDateTime;

import jakarta.persistence.*;

@Entity
@Table(name = "admin_recovery_codes")
public class AdminRecoveryCode {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "admin_credential_id", nullable = false)
    private AdminCredential adminCredential;

    @Column(name = "code_hash", nullable = false, unique = true)
    private String codeHash;

    @Column(name = "used_at")
    private OffsetDateTime usedAt;

    @Column(name = "created_at", nullable = false)
    private OffsetDateTime createdAt;

    protected AdminRecoveryCode() {
    }

    public AdminRecoveryCode(
            AdminCredential adminCredential,
            String codeHash
    ) {
        this.adminCredential = adminCredential;
        this.codeHash = codeHash;
        this.createdAt = OffsetDateTime.now();
    }

    public void markUsed() {
        if (this.usedAt != null) {
            throw new IllegalStateException(
                "Recovery code has already been used."
            );
        }

        this.usedAt = OffsetDateTime.now();
    }

    public Long getId() {
        return id;
    }

    public AdminCredential getAdminCredential() {
        return adminCredential;
    }

    public String getCodeHash() {
        return codeHash;
    }

    public OffsetDateTime getUsedAt() {
        return usedAt;
    }

    public OffsetDateTime getCreatedAt() {
        return createdAt;
    }

    public boolean isUsed() {
        return usedAt != null;
    }
}