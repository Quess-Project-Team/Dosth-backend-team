package com.dosth.backend.entity;

import com.dosth.backend.dto.ProfilePictureUrls;
import com.dosth.backend.service.AuthInputNormalizer;
import java.time.OffsetDateTime;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

@Entity
@Table(name = "customer_profiles")
public class CustomerProfile {

    @Id
    @Column(name = "user_id")
    private Long userId;

    @Column(name = "full_name", length = 150)
    private String fullName;

    @Column(name = "email", length = 254)
    private String email;

    @Column(name = "photo_object_key", length = 500)
    private String photoObjectKey;

    @Column(name = "photo_media_type", length = 50)
    private String photoMediaType;

    @Column(name = "photo_size_bytes")
    private Long photoSizeBytes;

    @Column(name = "photo_sha256", length = 64)
    private String photoSha256;

    @Column(name = "photo_updated_at")
    private OffsetDateTime photoUpdatedAt;

    @Column(name = "created_at", nullable = false)
    private OffsetDateTime createdAt;

    @Column(name = "updated_at", nullable = false)
    private OffsetDateTime updatedAt;

    protected CustomerProfile() {
    }

    public CustomerProfile(Long userId, String fullName) {
        this.userId = userId;
        this.fullName = fullName;
        this.createdAt = OffsetDateTime.now();
        this.updatedAt = this.createdAt;
    }

    public Long getUserId() {
        return userId;
    }

    public String getFullName() {
        return fullName;
    }

    public String getEmail() {
        return email;
    }

    public String getPhotoObjectKey() {
        return photoObjectKey;
    }

    public String getPhotoMediaType() {
        return photoMediaType;
    }

    public Long getPhotoSizeBytes() {
        return photoSizeBytes;
    }

    public String getPhotoSha256() {
        return photoSha256;
    }

    public OffsetDateTime getPhotoUpdatedAt() {
        return photoUpdatedAt;
    }

    public String getProfilePictureVersion() {
        if (photoObjectKey == null || photoMediaType == null || photoSizeBytes == null || photoSizeBytes <= 0) {
            return null;
        }
        return ProfilePictureUrls.versionToken(photoSha256);
    }

    public boolean hasProfilePicture() {
        return getProfilePictureVersion() != null;
    }

    public OffsetDateTime getCreatedAt() {
        return createdAt;
    }

    public OffsetDateTime getUpdatedAt() {
        return updatedAt;
    }

    public void changeFullName(String fullName) {
        this.fullName = fullName;
        this.updatedAt = OffsetDateTime.now();
    }

    public void changeEmail(String email) {
        this.email = AuthInputNormalizer.normalizeOptionalEmail(email);
        this.updatedAt = OffsetDateTime.now();
    }
}
