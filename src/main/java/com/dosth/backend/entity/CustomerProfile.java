package com.dosth.backend.entity;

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
