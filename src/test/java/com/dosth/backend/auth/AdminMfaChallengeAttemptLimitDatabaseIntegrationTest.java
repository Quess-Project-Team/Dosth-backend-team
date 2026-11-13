package com.dosth.backend.auth;

import com.dosth.backend.entity.AdminCredential;
import com.dosth.backend.entity.AdminMfaChallenge;
import com.dosth.backend.repository.AdminCredentialRepository;
import com.dosth.backend.service.AdminMfaChallengeService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(properties = {
    "jwt.secret=AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=",
    "admin.totp-encryption-key=AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA="
})
class AdminMfaChallengeAttemptLimitDatabaseIntegrationTest {

    @Autowired
    private AdminMfaChallengeService challengeService;

    @Autowired
    private AdminCredentialRepository credentialRepository;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    private static final long TEST_USER_ID = 99997L;
    private static final String TEST_USERNAME = "attempt_limit_admin";

    @BeforeEach
    void setUp() {
        cleanup();

        // 1. Insert test user in PostgreSQL
        jdbcTemplate.update("""
            INSERT INTO users (id, phone, role, status, created_at, updated_at)
            VALUES (?, '+919999999997', 'ADMIN'::user_role, 'ACTIVE'::user_status, NOW(), NOW())
            """, TEST_USER_ID);

        // 2. Insert admin credential in PostgreSQL
        jdbcTemplate.update("""
            INSERT INTO admin_credentials (user_id, username, password_hash, totp_enabled, totp_secret_encrypted, created_at, updated_at)
            VALUES (?, ?, '$2a$12$e8pA2v1YJ7P9zHkU6w.4x.abcdefghijklmnopqrstuvwxyz123456', TRUE, 'dummy-encrypted-secret', NOW(), NOW())
            """, TEST_USER_ID, TEST_USERNAME);
    }

    @AfterEach
    void tearDown() {
        cleanup();
    }

    private void cleanup() {
        jdbcTemplate.update("""
            DELETE FROM admin_mfa_challenges
            WHERE admin_credential_id IN (
                SELECT id FROM admin_credentials WHERE user_id = ?
            )
            """, TEST_USER_ID);
        jdbcTemplate.update("DELETE FROM admin_credentials WHERE user_id = ?", TEST_USER_ID);
        jdbcTemplate.update("DELETE FROM users WHERE id = ?", TEST_USER_ID);
    }

    @Test
    @DisplayName("Admin MFA challenge limits failed attempts to 5 and invalidates challenge on exhaustion")
    void testMfaChallengeAttemptLimitExhaustion() {
        AdminCredential credential = credentialRepository.findByUsername(TEST_USERNAME)
                .orElseThrow(() -> new IllegalStateException("Test credential not found"));

        // Issue LOGIN challenge
        String rawChallenge = challengeService.issueChallenge(credential, "LOGIN");
        assertThat(rawChallenge).isNotBlank();

        AdminMfaChallenge challenge = challengeService.findValidChallenge(rawChallenge, "LOGIN");
        assertThat(challenge).isNotNull();
        Long challengeId = challenge.getId();

        // First 5 failed attempt increments must succeed (return true)
        for (int i = 1; i <= 5; i++) {
            boolean recorded = challengeService.recordFailedAttempt(challengeId);
            assertThat(recorded)
                    .as("Attempt %d should be recorded successfully", i)
                    .isTrue();
        }

        // The 6th call must return false (attempt limit reached)
        boolean sixthAttemptRecorded = challengeService.recordFailedAttempt(challengeId);
        assertThat(sixthAttemptRecorded)
                .as("6th attempt must be rejected because attempt count >= 5")
                .isFalse();

        // After 5 failed attempts, findValidChallenge must return null (challenge invalidated)
        AdminMfaChallenge invalidChallenge = challengeService.findValidChallenge(rawChallenge, "LOGIN");
        assertThat(invalidChallenge)
                .as("Challenge with 5 failed attempts must no longer be considered valid")
                .isNull();

        // Verify attempt_count in the database is exactly 5
        Integer dbAttemptCount = jdbcTemplate.queryForObject(
                "SELECT attempt_count FROM admin_mfa_challenges WHERE id = ?",
                Integer.class,
                challengeId
        );
        assertThat(dbAttemptCount)
                .as("Database attempt_count must be exactly 5")
                .isEqualTo(5);
    }
}
