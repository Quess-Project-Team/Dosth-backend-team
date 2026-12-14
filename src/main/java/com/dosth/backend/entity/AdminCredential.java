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

    @Column(nullable = false, length = 100)
    private String username;

    @Column(name = "password_hash", nullable = false)
    private String passwordHash;

    @Column(name = "totp_secret_encrypted", columnDefinition = "text")
    private String totpSecretEncrypted;

    @Column(name = "totp_enabled", nullable = false)
    private boolean totpEnabled = false;

    @Column(name = "last_totp_step")
    private Long lastTotpStep;

    @Column(name = "must_change_password", nullable = false)
    private boolean mustChangePassword = false;

    @Column(name = "password_changed_at")
    private OffsetDateTime passwordChangedAt;

    @Column(name = "token_version", nullable = false)
    private long tokenVersion = 0L;

    @Column(name = "created_by")
    private Long createdBy;

    @Column(name = "deleted_at")
    private OffsetDateTime deletedAt;

    @Column(name = "deleted_by")
    private Long deletedBy;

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
        this(user, username, passwordHash, false, null);
    }

    public AdminCredential(
            User user,
            String username,
            String passwordHash,
            boolean mustChangePassword,
            Long createdBy
    ) {
        this.user = user;
        this.username = username;
        this.passwordHash = passwordHash;
        this.totpEnabled = false;
        this.mustChangePassword = mustChangePassword;
        this.tokenVersion = 0L;
        this.createdBy = createdBy;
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

    /** Updates the password hash cleanly, clears mustChangePassword, and rotates token_version. */
    public void rotatePassword(String newPasswordHash, OffsetDateTime changedAt) {
        this.passwordHash = newPasswordHash;
        this.mustChangePassword = false;
        this.passwordChangedAt = changedAt;
        this.tokenVersion += 1L;
        this.updatedAt = changedAt;
    }

    /** Resets password to an admin-generated temporary password without modifying passwordChangedAt. */
    public void resetTemporaryPassword(String newPasswordHash, OffsetDateTime now) {
        this.passwordHash = newPasswordHash;
        this.mustChangePassword = true;
        this.tokenVersion += 1L;
        this.updatedAt = now;
    }

    /** Bumps token_version cleanly without modifying password credentials. */
    public void bumpTokenVersion(OffsetDateTime now) {
        this.tokenVersion += 1L;
        this.updatedAt = now;
    }

    /** Marks the admin credential as soft-deleted and bumps token_version. */
    public void softDelete(Long actorUserId, OffsetDateTime now) {
        this.deletedAt = now;
        this.deletedBy = actorUserId;
        this.tokenVersion += 1L;
        this.updatedAt = now;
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

    public boolean isMustChangePassword() {
        return mustChangePassword;
    }

    public OffsetDateTime getPasswordChangedAt() {
        return passwordChangedAt;
    }

    public long getTokenVersion() {
        return tokenVersion;
    }

    public Long getCreatedBy() {
        return createdBy;
    }

    public OffsetDateTime getDeletedAt() {
        return deletedAt;
    }

    public Long getDeletedBy() {
        return deletedBy;
    }

    public boolean isDeleted() {
        return deletedAt != null;
    }

    public OffsetDateTime getCreatedAt() {
        return createdAt;
    }

    public OffsetDateTime getUpdatedAt() {
        return updatedAt;
    }
}