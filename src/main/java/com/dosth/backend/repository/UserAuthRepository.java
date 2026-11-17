package com.dosth.backend.repository;

import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

@Repository
public class UserAuthRepository {

    private final JdbcTemplate jdbcTemplate;

    private static final RowMapper<LoginAccount> LOGIN_ACCOUNT_ROW_MAPPER = (rs, rowNum) -> new LoginAccount(
        rs.getLong("user_id"),
        rs.getString("username"),
        rs.getString("password_hash"),
        rs.getString("role"),
        rs.getString("status"),
        rs.getString("phone"),
        rs.getString("name"),
        rs.getString("email"),
        rs.getString("approval_status")
    );

    public UserAuthRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public Optional<LoginAccount> findLoginAccount(String normalizedUsername) {
        String sql = """
            SELECT u.id AS user_id,
                   uc.username,
                   uc.password_hash,
                   u.role::text AS role,
                   u.status::text AS status,
                   u.phone,
                   COALESCE(cp.full_name, hp.full_name) AS name,
                   cp.email,
                   hp.approval_status::text AS approval_status
            FROM user_credentials uc
            JOIN users u ON u.id = uc.user_id
            LEFT JOIN customer_profiles cp ON cp.user_id = u.id
            LEFT JOIN helper_profiles hp ON hp.user_id = u.id
            WHERE uc.username = ?
            """;
        List<LoginAccount> results = jdbcTemplate.query(sql, LOGIN_ACCOUNT_ROW_MAPPER, normalizedUsername);
        return results.isEmpty() ? Optional.empty() : Optional.of(results.get(0));
    }

    public Optional<LoginAccount> findAccountSummary(Long userId) {
        String sql = """
            SELECT u.id AS user_id,
                   uc.username,
                   uc.password_hash,
                   u.role::text AS role,
                   u.status::text AS status,
                   u.phone,
                   COALESCE(cp.full_name, hp.full_name) AS name,
                   cp.email,
                   hp.approval_status::text AS approval_status
            FROM user_credentials uc
            JOIN users u ON u.id = uc.user_id
            LEFT JOIN customer_profiles cp ON cp.user_id = u.id
            LEFT JOIN helper_profiles hp ON hp.user_id = u.id
            WHERE u.id = ?
            """;
        List<LoginAccount> results = jdbcTemplate.query(sql, LOGIN_ACCOUNT_ROW_MAPPER, userId);
        return results.isEmpty() ? Optional.empty() : Optional.of(results.get(0));
    }

    public record LoginAccount(
        Long userId,
        String username,
        String passwordHash,
        String role,
        String status,
        String phone,
        String name,
        String email,
        String approvalStatus
    ) {}
}
