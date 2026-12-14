package com.dosth.backend.auth;

import com.dosth.backend.entity.AdminCredential;
import com.dosth.backend.repository.AdminCredentialRepository;
import com.dosth.backend.service.AdminCredentialProvisioningService;
import java.util.Arrays;
import java.util.Optional;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import static org.mockito.ArgumentMatchers.any;
import org.mockito.Mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import org.mockito.MockitoAnnotations;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.util.ReflectionTestUtils;

import com.dosth.backend.entity.User;
import com.dosth.backend.repository.UserRepository;
import com.dosth.backend.entity.UserRole;
import com.dosth.backend.entity.UserStatus;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class AdminCredentialProvisioningServiceTest {

    @Mock
    private UserRepository userRepository;

    @Mock
    private AdminCredentialRepository credentialRepository;

    @Mock
    private PasswordEncoder passwordEncoder;

    private AdminCredentialProvisioningService provisioningService;

    private User validAdminUser;

    @BeforeEach
    void setUp() {
        MockitoAnnotations.openMocks(this);

        provisioningService = new AdminCredentialProvisioningService(
                userRepository,
                credentialRepository,
                passwordEncoder
        );

        validAdminUser = createTestUser(10001L, UserRole.ADMIN, UserStatus.ACTIVE);
    }

    private User createTestUser(Long id, UserRole role, UserStatus status) {
        try {
            var constructor = User.class.getDeclaredConstructor();
            constructor.setAccessible(true);
            User user = constructor.newInstance();
            ReflectionTestUtils.setField(user, "id", id);
            ReflectionTestUtils.setField(user, "role", role);
            ReflectionTestUtils.setField(user, "status", status);
            ReflectionTestUtils.setField(user, "phone", "+919876543210");
            return user;
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    @Test
    @DisplayName("1. Successful provisioning creates credential with normalized username, BCrypt hash, and TOTP disabled")
    void testProvisionSuccess() {
        when(userRepository.findById(10001L)).thenReturn(Optional.of(validAdminUser));
        when(credentialRepository.findByUser_Id(10001L)).thenReturn(Optional.empty());
        when(credentialRepository.findByUsername("super_admin")).thenReturn(Optional.empty());
        when(passwordEncoder.encode(any())).thenReturn("$2a$12$mockHashedPasswordValueString");

        char[] password = "InitialSecurePassword123!".toCharArray();

        try {
            when(credentialRepository.save(any(AdminCredential.class)))
                    .thenAnswer(invocation -> invocation.getArgument(0));

            AdminCredential result = provisioningService.provision(
                    10001L,
                    "  Super_Admin  ",
                    password
            );

            assertThat(result).isNotNull();
            assertThat(result.getUser()).isEqualTo(validAdminUser);
            assertThat(result.getUsername()).isEqualTo("super_admin");
            assertThat(result.getPasswordHash()).isEqualTo("$2a$12$mockHashedPasswordValueString");
            assertThat(result.isTotpEnabled()).isFalse();
            assertThat(result.getTotpSecretEncrypted()).isNull();
            assertThat(result.getLastTotpStep()).isNull();

            ArgumentCaptor<AdminCredential> captor = ArgumentCaptor.forClass(AdminCredential.class);
            verify(credentialRepository).save(captor.capture());
            assertThat(captor.getValue().getUsername()).isEqualTo("super_admin");
        } finally {
            Arrays.fill(password, '\0');
            for (char c : password) {
                assertThat(c).isEqualTo('\0');
            }
        }
    }

    @Test
    @DisplayName("2. Provisioning fails when target user is not found")
    void testProvisionUserNotFound() {
        when(userRepository.findById(99999L)).thenReturn(Optional.empty());

        char[] password = "Password@123".toCharArray();
        try {
            assertThatThrownBy(() -> provisioningService.provision(99999L, "admin_user", password))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("User ID not found: 99999");

            verify(credentialRepository, never()).save(any());
        } finally {
            Arrays.fill(password, '\0');
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"CUSTOMER", "HELPER"})
    @DisplayName("3. Provisioning fails when target user has non-ADMIN role")
    void testProvisionWrongRole(String roleName) {
        UserRole nonAdminRole = UserRole.valueOf(roleName);
        User nonAdminUser = createTestUser(10002L, nonAdminRole, UserStatus.ACTIVE);
        when(userRepository.findById(10002L)).thenReturn(Optional.of(nonAdminUser));

        char[] password = "Password@123".toCharArray();
        try {
            assertThatThrownBy(() -> provisioningService.provision(10002L, "admin_user", password))
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("Target user does not have ADMIN role: 10002");

            verify(credentialRepository, never()).save(any());
        } finally {
            Arrays.fill(password, '\0');
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"SUSPENDED", "DEACTIVATED"})
    @DisplayName("4. Provisioning fails when target Admin user is inactive")
    void testProvisionInactiveUser(String statusName) {
        UserStatus inactiveStatus = UserStatus.valueOf(statusName);
        User inactiveUser = createTestUser(10003L, UserRole.ADMIN, inactiveStatus);
        when(userRepository.findById(10003L)).thenReturn(Optional.of(inactiveUser));

        char[] password = "Password@123".toCharArray();
        try {
            assertThatThrownBy(() -> provisioningService.provision(10003L, "admin_user", password))
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("Target user is not ACTIVE: 10003");

            verify(credentialRepository, never()).save(any());
        } finally {
            Arrays.fill(password, '\0');
        }
    }

    @Test
    @DisplayName("5. Provisioning rejects duplicate credentials for the same user")
    void testProvisionDuplicateUserCredentialsRejected() {
        when(userRepository.findById(10001L)).thenReturn(Optional.of(validAdminUser));
        AdminCredential existing = new AdminCredential(validAdminUser, "existing_admin", "existing_hash");
        when(credentialRepository.findByUser_Id(10001L)).thenReturn(Optional.of(existing));

        char[] password = "Password@123".toCharArray();
        try {
            assertThatThrownBy(() -> provisioningService.provision(10001L, "new_username", password))
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("Admin credentials already exist for user ID: 10001");

            verify(credentialRepository, never()).save(any());
        } finally {
            Arrays.fill(password, '\0');
        }
    }

    @Test
    @DisplayName("6. Provisioning rejects duplicate username")
    void testProvisionDuplicateUsernameRejected() {
        when(userRepository.findById(10001L)).thenReturn(Optional.of(validAdminUser));
        when(credentialRepository.findByUser_Id(10001L)).thenReturn(Optional.empty());

        User otherAdmin = createTestUser(10002L, UserRole.ADMIN, UserStatus.ACTIVE);
        AdminCredential existing = new AdminCredential(otherAdmin, "admin_user", "existing_hash");
        when(credentialRepository.findByUsername("admin_user")).thenReturn(Optional.of(existing));

        char[] password = "Password@123".toCharArray();
        try {
            assertThatThrownBy(() -> provisioningService.provision(10001L, "Admin_User", password))
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("Username is already taken: admin_user");

            verify(credentialRepository, never()).save(any());
        } finally {
            Arrays.fill(password, '\0');
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "  ", "ab", "user with spaces", "user@special!"})
    @DisplayName("7. Provisioning rejects invalid or blank usernames")
    void testProvisionInvalidUsernames(String invalidUsername) {
        char[] password = "Password@123".toCharArray();
        try {
            assertThatThrownBy(() -> provisioningService.provision(10001L, invalidUsername, password))
                    .isInstanceOf(IllegalArgumentException.class);

            verify(credentialRepository, never()).save(any());
        } finally {
            Arrays.fill(password, '\0');
        }
    }

    @Test
    @DisplayName("8. Provisioning rejects null or short passwords (< 8 characters)")
    void testProvisionBlankOrShortPassword() {
        assertThatThrownBy(() -> provisioningService.provision(10001L, "admin_user", null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Password cannot be blank");

        assertThatThrownBy(() -> provisioningService.provision(10001L, "admin_user", new char[0]))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Password cannot be blank");

        char[] shortPassword = "short".toCharArray();
        try {
            assertThatThrownBy(() -> provisioningService.provision(10001L, "admin_user", shortPassword))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("Password must be at least 8 characters");
        } finally {
            Arrays.fill(shortPassword, '\0');
        }
    }

    @Test
    @DisplayName("9. Provisioning rejects passwords exceeding BCrypt's 72-byte UTF-8 limit")
    void testProvisionExceedingBcryptByteLimitRejected() {
        // 73 ASCII characters = 73 bytes in UTF-8 (exceeds BCrypt limit of 72)
        char[] longPassword = new char[73];
        Arrays.fill(longPassword, 'A');

        try {
            assertThatThrownBy(() -> provisioningService.provision(10001L, "admin_user", longPassword))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("Password exceeds BCrypt maximum length of 72 UTF-8 bytes (actual: 73 bytes)");

            verify(credentialRepository, never()).save(any());
        } finally {
            Arrays.fill(longPassword, '\0');
        }
    }

    @Test
    @DisplayName("10. Provisioning rejects multi-byte UTF-8 password exceeding 72 bytes even if character count <= 72")
    void testProvisionMultiByteUtf8Exceeding72Bytes() {
        // Euro symbol '€' (U+20AC) requires 3 bytes in UTF-8
        // 25 euro symbols = 25 characters, but 25 * 3 = 75 bytes in UTF-8 (> 72)
        char[] multiBytePassword = new char[25];
        Arrays.fill(multiBytePassword, '\u20AC');

        try {
            assertThatThrownBy(() -> provisioningService.provision(10001L, "admin_user", multiBytePassword))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("Password exceeds BCrypt maximum length of 72 UTF-8 bytes (actual: 75 bytes)");

            verify(credentialRepository, never()).save(any());
        } finally {
            Arrays.fill(multiBytePassword, '\0');
        }
    }

    @Test
    @DisplayName("11. Database uniqueness constraint violation propagates directly to caller for transaction rollback")
    void testProvisionDatabaseConstraintViolationPropagates() {
        when(userRepository.findById(10001L)).thenReturn(Optional.of(validAdminUser));
        when(credentialRepository.findByUser_Id(10001L)).thenReturn(Optional.empty());
        when(credentialRepository.findByUsername("admin_user")).thenReturn(Optional.empty());
        when(passwordEncoder.encode(any())).thenReturn("hashed_password");
        when(credentialRepository.save(any(AdminCredential.class)))
                .thenThrow(new DataIntegrityViolationException("Unique constraint violation"));

        char[] password = "Password@123".toCharArray();
        try {
            assertThatThrownBy(() -> provisioningService.provision(10001L, "admin_user", password))
                    .isInstanceOf(DataIntegrityViolationException.class)
                    .hasMessageContaining("Unique constraint violation");
        } finally {
            Arrays.fill(password, '\0');
        }
    }

    @Test
    @DisplayName("12. Provisioning enforces strict password complexity and username exclusion")
    void testProvisionRejectsWeakAndUsernamePasswords() {
        char[] missingSpecial = "WeakPass1234".toCharArray();
        char[] containsUsername = "MyAdmin_User@1".toCharArray();
        try {
            assertThatThrownBy(() -> provisioningService.provision(10001L, "admin_user", missingSpecial))
                    .isInstanceOf(IllegalArgumentException.class);
            assertThatThrownBy(() -> provisioningService.provision(10001L, "admin_user", containsUsername))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("username");
        } finally {
            Arrays.fill(missingSpecial, '\0');
            Arrays.fill(containsUsername, '\0');
        }
    }
}
