package com.dosth.backend.entity;

import java.time.OffsetDateTime;

import com.dosth.backend.entity.User;

import jakarta.persistence.*;

@Entity
@Table(name = "admin_credentials")
public class AdminCredential {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @OneToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "user_id", nullable = false, unique = true)
    private User user;

    @Column(nullable = false, unique = true, length = 100)
    private String username;

    @Column(name = "password_hash", nullable = false)
    private String passwordHash;

    @Column(name = "totp_secret_encrypted", columnDefinition = "text")
    private String totpSecretEncrypted;

    @Column(name = "totp_enabled", nullable = false)
    private boolean totpEnabled = false;

    @Column(name = "last_totp_step")
    private Long lastTotpStep;

    @Column(name = "created_at", nullable = false)
    private OffsetDateTime createdAt;

    @Column(name = "updated_at", nullable = false)
    private OffsetDateTime updatedAt;

    protected AdminCredential() {
    }

    public AdminCredential(
            User user,
            String username,
            String passwordHash
    ) {
        this.user = user;
        this.username = username;
        this.passwordHash = passwordHash;
        this.totpEnabled = false;
        this.createdAt = OffsetDateTime.now();
        this.updatedAt = this.createdAt;
    }

    public void setTotpSecretEncrypted(String encryptedSecret) {
        this.totpSecretEncrypted = encryptedSecret;
        this.updatedAt = OffsetDateTime.now();
    }

    public void enableTotp() {
        if (this.totpSecretEncrypted == null) {
            throw new IllegalStateException(
                "TOTP secret must be configured before enabling TOTP."
            );
        }

        this.totpEnabled = true;
        this.updatedAt = OffsetDateTime.now();
    }

    public void recordLastTotpStep(long step) {
        this.lastTotpStep = step;
        this.updatedAt = OffsetDateTime.now();
    }

    public Long getId() {
        return id;
    }

    public User getUser() {
        return user;
    }

    public String getUsername() {
        return username;
    }

    public String getPasswordHash() {
        return passwordHash;
    }

    public String getTotpSecretEncrypted() {
        return totpSecretEncrypted;
    }

    public boolean isTotpEnabled() {
        return totpEnabled;
    }

    public Long getLastTotpStep() {
        return lastTotpStep;
    }

    public OffsetDateTime getCreatedAt() {
        return createdAt;
    }

    public OffsetDateTime getUpdatedAt() {
        return updatedAt;
    }
}