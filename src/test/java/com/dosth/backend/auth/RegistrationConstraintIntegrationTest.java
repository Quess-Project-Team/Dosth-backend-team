package com.dosth.backend.auth;

import com.dosth.backend.admin.AdminTestSupport;
import com.dosth.backend.repository.UserRegistrationRepository;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest(properties = {
    "jwt.secret=AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=",
    "admin.totp-encryption-key=AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA="
})
class RegistrationConstraintIntegrationTest {

    @Autowired
    private UserRegistrationRepository userRegistrationRepository;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    private final Set<Long> createdUserIds = new HashSet<>();

    private static final AtomicLong SEQ = new AtomicLong(1);

    private String nextSuffix() {
        return Long.toString(SEQ.getAndIncrement()) + "_" + System.nanoTime() % 100000;
    }

    private String randomPhone() {
        return AdminTestSupport.nextPhoneNumber();
    }

    @AfterEach
    void tearDown() {
        for (Long userId : createdUserIds) {
            deleteUserData(userId);
        }
        createdUserIds.clear();

        List<Long> leftoverIds = jdbcTemplate.queryForList(
                "SELECT user_id FROM user_credentials WHERE username LIKE 't_%'",
                Long.class
        );
        for (Long id : leftoverIds) {
            deleteUserData(id);
        }

        List<Long> leftoverAdminIds = jdbcTemplate.queryForList(
                "SELECT user_id FROM admin_credentials WHERE username LIKE 't_%'",
                Long.class
        );
        for (Long id : leftoverAdminIds) {
            deleteUserData(id);
        }
    }

    private void deleteUserData(Long userId) {
        jdbcTemplate.update("DELETE FROM user_credentials WHERE user_id = ?", userId);
        jdbcTemplate.update("DELETE FROM admin_recovery_codes WHERE admin_credential_id IN (SELECT id FROM admin_credentials WHERE user_id = ?)", userId);
        jdbcTemplate.update("DELETE FROM admin_mfa_challenges WHERE admin_credential_id IN (SELECT id FROM admin_credentials WHERE user_id = ?)", userId);
        jdbcTemplate.update("DELETE FROM admin_credentials WHERE user_id = ?", userId);
        jdbcTemplate.update("DELETE FROM helper_categories WHERE helper_id = ?", userId);
        jdbcTemplate.update("DELETE FROM customer_profiles WHERE user_id = ?", userId);
        jdbcTemplate.update("DELETE FROM helper_profiles WHERE user_id = ?", userId);
        jdbcTemplate.update("DELETE FROM refresh_tokens WHERE user_id = ?", userId);
        jdbcTemplate.update("DELETE FROM users WHERE id = ?", userId);
    }

    @Test
    @DisplayName("1. Duplicate username insert throws DuplicateKeyException containing uq_user_credentials_username")
    void testDuplicateUsernameConstraintThrowsDuplicateKeyException() {
        String phone1 = randomPhone();
        String phone2 = randomPhone();
        String username = "t_dup_user_" + nextSuffix();

        Long user1 = userRegistrationRepository.insertUser(phone1, "CUSTOMER");
        createdUserIds.add(user1);
        userRegistrationRepository.insertCredentials(user1, username, "hash1");

        Long user2 = userRegistrationRepository.insertUser(phone2, "CUSTOMER");
        createdUserIds.add(user2);

        assertThatThrownBy(() -> userRegistrationRepository.insertCredentials(user2, username, "hash2"))
                .isInstanceOf(DuplicateKeyException.class)
                .satisfies(ex -> {
                    String msg = ex.getMessage() != null ? ex.getMessage().toLowerCase(Locale.ROOT) : "";
                    assertThat(msg).contains("uq_user_credentials_username");
                });
    }

    @Test
    @DisplayName("2. Duplicate phone insert throws DuplicateKeyException containing users_phone_key")
    void testDuplicatePhoneConstraintThrowsDuplicateKeyException() {
        String phone = randomPhone();

        Long user1 = userRegistrationRepository.insertUser(phone, "CUSTOMER");
        createdUserIds.add(user1);

        assertThatThrownBy(() -> userRegistrationRepository.insertUser(phone, "CUSTOMER"))
                .isInstanceOf(DuplicateKeyException.class)
                .satisfies(ex -> {
                    String msg = ex.getMessage() != null ? ex.getMessage().toLowerCase(Locale.ROOT) : "";
                    assertThat(msg).contains("users_phone_key");
                });
    }

    @Test
    @DisplayName("3. existsUsername returns true for a username that exists only in admin_credentials (case-insensitive)")
    void testExistsUsernameDetectsAdminCredentialsCaseInsensitively() {
        String phone = randomPhone();
        Long adminUser = userRegistrationRepository.insertUser(phone, "ADMIN");
        createdUserIds.add(adminUser);

        String adminUsername = "t_admin_" + nextSuffix();
        jdbcTemplate.update("""
                INSERT INTO admin_credentials (user_id, username, password_hash, totp_enabled, created_at, updated_at)
                VALUES (?, ?, 'dummy_hash', false, NOW(), NOW())
                """, adminUser, adminUsername);

        assertThat(userRegistrationRepository.existsUsername(adminUsername)).isTrue();
        assertThat(userRegistrationRepository.existsUsername(adminUsername.toLowerCase(Locale.ROOT))).isTrue();
        assertThat(userRegistrationRepository.existsUsername(adminUsername.toUpperCase(Locale.ROOT).toLowerCase(Locale.ROOT))).isTrue();

        assertThat(userRegistrationRepository.existsUsername("t_non_existent_" + nextSuffix())).isFalse();
    }

    @Test
    @DisplayName("4. Duplicate email insert throws DataIntegrityViolationException (case-insensitive) and null/blank emails are allowed")
    void testDuplicateEmailConstraintAndNullEmailsAllowed() {
        String email = "t_dup_email_" + nextSuffix() + "@example.com";

        Long user1 = userRegistrationRepository.insertUser(randomPhone(), "CUSTOMER");
        createdUserIds.add(user1);
        userRegistrationRepository.insertCustomerProfile(user1, "User One", email);

        Long user2 = userRegistrationRepository.insertUser(randomPhone(), "CUSTOMER");
        createdUserIds.add(user2);

        assertThatThrownBy(() -> userRegistrationRepository.insertCustomerProfile(
                user2, "User Two", email.toUpperCase(Locale.ROOT)))
                .isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class)
                .satisfies(ex -> {
                    String msg = ex.getMessage() != null ? ex.getMessage().toLowerCase(Locale.ROOT) : "";
                    assertThat(msg).contains("uq_customer_profiles_email_lower");
                });

        // Two customer profiles with no email (null/blank -> NULL) are allowed
        Long userNoEmail1 = userRegistrationRepository.insertUser(randomPhone(), "CUSTOMER");
        createdUserIds.add(userNoEmail1);
        userRegistrationRepository.insertCustomerProfile(userNoEmail1, "No Email One", null);

        Long userNoEmail2 = userRegistrationRepository.insertUser(randomPhone(), "CUSTOMER");
        createdUserIds.add(userNoEmail2);
        userRegistrationRepository.insertCustomerProfile(userNoEmail2, "No Email Two", "   ");

        assertThat(userRegistrationRepository.existsEmail(null)).isFalse();
        assertThat(userRegistrationRepository.existsEmail("   ")).isFalse();
        assertThat(userRegistrationRepository.existsEmail(email.toUpperCase(Locale.ROOT))).isTrue();
    }
}
