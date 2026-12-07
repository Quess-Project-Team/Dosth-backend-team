package com.dosth.backend.repository;

import com.dosth.backend.service.AuthInputNormalizer;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class UserRegistrationRepository {

    private final JdbcTemplate jdbcTemplate;

    public UserRegistrationRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public boolean existsUsername(String normalizedUsername) {
        String sql = """
            SELECT (
                EXISTS(SELECT 1 FROM user_credentials WHERE username = ?)
                OR
                EXISTS(SELECT 1 FROM admin_credentials WHERE lower(username) = ?)
            )
            """;
        return Boolean.TRUE.equals(
            jdbcTemplate.queryForObject(sql, Boolean.class, normalizedUsername, normalizedUsername)
        );
    }

    public boolean existsPhone(String phone) {
        String sql = "SELECT EXISTS(SELECT 1 FROM users WHERE phone = ?)";
        return Boolean.TRUE.equals(
            jdbcTemplate.queryForObject(sql, Boolean.class, phone)
        );
    }

    public boolean existsEmail(String normalizedEmail) {
        String normalized = AuthInputNormalizer.normalizeOptionalEmail(normalizedEmail);
        if (normalized == null) {
            return false;
        }
        String sql = """
            SELECT EXISTS(
                SELECT 1 FROM customer_profiles
                WHERE email IS NOT NULL AND email <> '' AND lower(email) = ?
            )
            """;
        return Boolean.TRUE.equals(
            jdbcTemplate.queryForObject(sql, Boolean.class, normalized)
        );
    }

    public Long insertUser(String phone, String role) {
        String sql = """
            INSERT INTO users (phone, role, status, created_at, updated_at)
            VALUES (?, CAST(? AS user_role), 'ACTIVE', NOW(), NOW())
            RETURNING id
            """;
        return jdbcTemplate.queryForObject(sql, Long.class, phone, role);
    }

    public void insertCustomerProfile(Long userId, String fullName, String email) {
        String normalizedEmail = AuthInputNormalizer.normalizeOptionalEmail(email);
        String sql = """
            INSERT INTO customer_profiles (user_id, full_name, email, created_at, updated_at)
            VALUES (?, ?, ?, NOW(), NOW())
            """;
        jdbcTemplate.update(sql, userId, fullName, normalizedEmail);
    }

    public void insertHelperProfile(Long userId, String fullName) {
        String sql = """
            INSERT INTO helper_profiles (user_id, full_name, approval_status, created_at, updated_at)
            VALUES (?, ?, 'PENDING_APPROVAL', NOW(), NOW())
            """;
        jdbcTemplate.update(sql, userId, fullName);
    }

    public void insertCredentials(Long userId, String username, String passwordHash) {
        String sql = """
            INSERT INTO user_credentials (user_id, username, password_hash, password_changed_at, created_at, updated_at)
            VALUES (?, ?, ?, NOW(), NOW(), NOW())
            """;
        jdbcTemplate.update(sql, userId, username, passwordHash);
    }
}
