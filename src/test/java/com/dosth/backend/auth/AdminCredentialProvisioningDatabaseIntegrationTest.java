package com.dosth.backend.auth;

import com.dosth.backend.repository.AdminCredentialRepository;
import com.dosth.backend.service.AdminCredentialProvisioningService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.SpyBean;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.Arrays;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.doReturn;

@SpringBootTest(properties = {
    "jwt.secret=AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=",
    "admin.totp-encryption-key=AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA="
})
class AdminCredentialProvisioningDatabaseIntegrationTest {

    @Autowired
    private AdminCredentialProvisioningService provisioningService;

    @SpyBean
    private AdminCredentialRepository credentialRepository;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    private static final long TEST_USER_1 = 99998L;
    private static final long TEST_USER_2 = 99999L;

    @BeforeEach
    void setUp() {
        // Targeted JDBC cleanup: remove only test credentials and test users
        jdbcTemplate.update("DELETE FROM admin_credentials WHERE user_id IN (?, ?)", TEST_USER_1, TEST_USER_2);
        jdbcTemplate.update("DELETE FROM users WHERE id IN (?, ?)", TEST_USER_1, TEST_USER_2);

        // Create two isolated test users in PostgreSQL
        jdbcTemplate.update("""
            INSERT INTO users (id, phone, role, status, created_at, updated_at)
            VALUES (?, '+919999999998', 'ADMIN'::user_role, 'ACTIVE'::user_status, NOW(), NOW())
            """, TEST_USER_1);
        jdbcTemplate.update("""
            INSERT INTO users (id, phone, role, status, created_at, updated_at)
            VALUES (?, '+919999999999', 'ADMIN'::user_role, 'ACTIVE'::user_status, NOW(), NOW())
            """, TEST_USER_2);
    }

    @AfterEach
    void tearDown() {
        // Targeted JDBC cleanup: guarantee only test credentials and test users are removed
        jdbcTemplate.update("DELETE FROM admin_credentials WHERE user_id IN (?, ?)", TEST_USER_1, TEST_USER_2);
        jdbcTemplate.update("DELETE FROM users WHERE id IN (?, ?)", TEST_USER_1, TEST_USER_2);
    }

    @Test
    @DisplayName("Database uniqueness constraint violation in PostgreSQL rolls back transaction with zero partial credential")
    void testDatabaseUniquenessConstraintViolationRollsBackTransaction() {
        char[] passwordUser1 = "ValidPassword123!".toCharArray();
        char[] passwordUser2 = "AnotherPassword123!".toCharArray();

        try {
            // 1. Successfully provision TEST_USER_1 with username "existing_admin"
            provisioningService.provision(TEST_USER_1, "existing_admin", passwordUser1);

            Long initialCount = jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM admin_credentials WHERE user_id IN (?, ?)",
                    Long.class,
                    TEST_USER_1, TEST_USER_2
            );
            assertThat(initialCount).isEqualTo(1L);

            // 2. Simulate concurrent race condition: spy findByUsername to return empty so service proceeds to database saveAndFlush
            doReturn(Optional.empty()).when(credentialRepository).findByUsername("existing_admin");

            // 3. Attempt to provision TEST_USER_2 with the duplicate username "existing_admin"
            // This triggers a REAL PostgreSQL unique constraint violation on admin_credentials(username)
            assertThatThrownBy(() ->
                    provisioningService.provision(TEST_USER_2, "existing_admin", passwordUser2)
            ).isInstanceOf(DataIntegrityViolationException.class);

            // 4. Verify PostgreSQL transaction rollback:
            // TEST_USER_2 must have 0 persisted credentials
            Long user2CredentialCount = jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM admin_credentials WHERE user_id = ?",
                    Long.class,
                    TEST_USER_2
            );
            assertThat(user2CredentialCount).isEqualTo(0L);

            // Total count for test users in database must remain exactly 1 (only TEST_USER_1), no corrupted or partial row
            Long finalCount = jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM admin_credentials WHERE user_id IN (?, ?)",
                    Long.class,
                    TEST_USER_1, TEST_USER_2
            );
            assertThat(finalCount).isEqualTo(1L);
        } finally {
            Arrays.fill(passwordUser1, '\0');
            Arrays.fill(passwordUser2, '\0');
        }
    }
}
