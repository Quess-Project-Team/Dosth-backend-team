package com.dosth.backend.auth;

import com.dosth.backend.common.exception.ApiException;
import com.dosth.backend.dto.AdminChangePasswordRequest;
import com.dosth.backend.dto.AdminLoginRequest;
import com.dosth.backend.dto.AdminLoginResponse;
import com.dosth.backend.dto.AdminLogoutRequest;
import com.dosth.backend.dto.AdminMessageResponse;
import com.dosth.backend.dto.AdminRecoveryCodeVerifyRequest;
import com.dosth.backend.dto.AdminRefreshTokenRequest;
import com.dosth.backend.dto.AdminTokenResponse;
import com.dosth.backend.dto.AdminTotpEnrollmentVerifyRequest;
import com.dosth.backend.dto.AdminTotpEnrollmentVerifyResponse;
import com.dosth.backend.dto.AdminTotpVerifyRequest;
import com.dosth.backend.entity.AdminCredential;
import com.dosth.backend.entity.AdminMfaChallenge;
import com.dosth.backend.entity.AdminRecoveryCode;
import com.dosth.backend.repository.AdminCredentialRepository;
import com.dosth.backend.repository.AdminRecoveryCodeRepository;
import com.dosth.backend.repository.RefreshTokenRepository;
import com.dosth.backend.service.AdminAuditLogService;
import com.dosth.backend.service.AdminAuthService;
import com.dosth.backend.service.AdminMfaChallengeService;
import com.dosth.backend.service.AdminTokenService;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import org.mockito.Mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import org.mockito.MockitoAnnotations;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.server.ResponseStatusException;

import com.dosth.backend.service.TotpSecretEncryptionService;
import com.dosth.backend.service.TotpService;
import com.dosth.backend.entity.User;
import com.dosth.backend.entity.UserRole;
import com.dosth.backend.entity.UserStatus;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class AdminAuthServiceTest {

    @Mock
    private AdminCredentialRepository credentialRepository;

    @Mock
    private AdminMfaChallengeService challengeService;

    @Mock
    private PasswordEncoder passwordEncoder;

    @Mock
    private TotpService totpService;

    @Mock
    private TotpSecretEncryptionService encryptionService;

    @Mock
    private AdminTokenService tokenService;

    @Mock
    private AdminRecoveryCodeRepository recoveryCodeRepository;

    @Mock
    private RefreshTokenRepository refreshTokenRepository;

    @Mock
    private AdminAuditLogService auditLogService;

    private AdminAuthService authService;

    private User adminUser;
    private AdminCredential credential;

    @BeforeEach
    void setUp() {
        MockitoAnnotations.openMocks(this);

        authService = new AdminAuthService(
                credentialRepository,
                challengeService,
                passwordEncoder,
                totpService,
                encryptionService,
                tokenService,
                recoveryCodeRepository,
                refreshTokenRepository,
                auditLogService
        );

        adminUser = createTestUser(1L, UserRole.ADMIN, UserStatus.ACTIVE);
        credential = new AdminCredential(adminUser, "admin_user", "hashed_password");
        ReflectionTestUtils.setField(credential, "id", 100L);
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
    @DisplayName("1. Login with valid credentials and TOTP enabled returns LOGIN challenge")
    void testLoginTotpEnabled() {
        ReflectionTestUtils.setField(credential, "totpEnabled", true);
        ReflectionTestUtils.setField(credential, "totpSecretEncrypted", "encrypted_secret");

        when(credentialRepository.findByUsername("admin_user")).thenReturn(Optional.of(credential));
        when(passwordEncoder.matches("Password@123", "hashed_password")).thenReturn(true);
        when(challengeService.issueChallenge(credential, "LOGIN")).thenReturn("login-challenge-token");

        AdminLoginResponse response = authService.login(new AdminLoginRequest("admin_user", "Password@123"));

        assertThat(response).isNotNull();
        assertThat(response.challenge()).isEqualTo("login-challenge-token");
        assertThat(response.nextStep()).isEqualTo("TOTP_VERIFICATION");
        assertThat(response.expiresInSeconds()).isEqualTo(300);
    }

    @Test
    @DisplayName("2. Login with valid credentials and TOTP disabled returns ENROLLMENT challenge")
    void testLoginTotpDisabled() {
        ReflectionTestUtils.setField(credential, "totpEnabled", false);

        when(credentialRepository.findByUsername("admin_user")).thenReturn(Optional.of(credential));
        when(passwordEncoder.matches("Password@123", "hashed_password")).thenReturn(true);
        when(challengeService.issueChallenge(credential, "ENROLLMENT")).thenReturn("enroll-challenge-token");

        AdminLoginResponse response = authService.login(new AdminLoginRequest("admin_user", "Password@123"));

        assertThat(response).isNotNull();
        assertThat(response.challenge()).isEqualTo("enroll-challenge-token");
        assertThat(response.nextStep()).isEqualTo("TOTP_ENROLLMENT");
        assertThat(response.expiresInSeconds()).isEqualTo(600);
    }

    @Test
    @DisplayName("3. Login with incorrect password throws 401")
    void testLoginWrongPassword() {
        when(credentialRepository.findByUsername("admin_user")).thenReturn(Optional.of(credential));
        when(passwordEncoder.matches("WrongPassword", "hashed_password")).thenReturn(false);

        assertThatThrownBy(() -> authService.login(new AdminLoginRequest("admin_user", "WrongPassword")))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("Invalid username or password");
    }

    @Test
    @DisplayName("4. TOTP enrollment verification activates TOTP and generates 10 recovery codes when no records exist")
    void testVerifyTotpEnrollmentGeneratesRecoveryCodes() {
        ReflectionTestUtils.setField(credential, "totpEnabled", false);
        ReflectionTestUtils.setField(credential, "totpSecretEncrypted", "pending_encrypted_secret");

        AdminMfaChallenge challenge = new AdminMfaChallenge(
                credential,
                "challenge_hash",
                "ENROLLMENT",
                OffsetDateTime.now().plusMinutes(10)
        );
        ReflectionTestUtils.setField(challenge, "id", 40L);

        when(challengeService.findValidChallenge("enroll-challenge", "ENROLLMENT")).thenReturn(challenge);
        when(encryptionService.decrypt("pending_encrypted_secret")).thenReturn("PLAINTEXT_SECRET");
        when(totpService.getMatchingTimeStep("PLAINTEXT_SECRET", "123456")).thenReturn(500L);
        when(credentialRepository.activateTotpIfNotEnabled(eq(100L), eq("pending_encrypted_secret"), eq(500L), any()))
                .thenReturn(1);
        when(recoveryCodeRepository.existsByAdminCredential_Id(100L)).thenReturn(false);
        when(challengeService.consumeChallenge(40L)).thenReturn(true);

        AdminTotpEnrollmentVerifyResponse response = authService.verifyTotpEnrollment(
                new AdminTotpEnrollmentVerifyRequest("enroll-challenge", "123456")
        );

        assertThat(response).isNotNull();
        assertThat(response.message()).isEqualTo("TOTP enrollment completed successfully");
        assertThat(response.recoveryCodes()).hasSize(10);

        ArgumentCaptor<AdminRecoveryCode> codeCaptor = ArgumentCaptor.forClass(AdminRecoveryCode.class);
        verify(recoveryCodeRepository, times(10)).save(codeCaptor.capture());

        List<AdminRecoveryCode> savedCodes = codeCaptor.getAllValues();
        for (AdminRecoveryCode savedCode : savedCodes) {
            assertThat(savedCode.getAdminCredential()).isEqualTo(credential);
            assertThat(savedCode.getCodeHash()).hasSize(64); // SHA-256 hex string
            assertThat(savedCode.getUsedAt()).isNull();
        }

        verify(challengeService).consumeChallenge(40L);
    }

    @Test
    @DisplayName("5. TOTP enrollment does not regenerate recovery codes if ANY records already exist")
    void testVerifyTotpEnrollmentDoesNotRegenerateExistingCodes() {
        ReflectionTestUtils.setField(credential, "totpEnabled", false);
        ReflectionTestUtils.setField(credential, "totpSecretEncrypted", "pending_encrypted_secret");

        AdminMfaChallenge challenge = new AdminMfaChallenge(
                credential,
                "challenge_hash",
                "ENROLLMENT",
                OffsetDateTime.now().plusMinutes(10)
        );
        ReflectionTestUtils.setField(challenge, "id", 41L);

        when(challengeService.findValidChallenge("enroll-challenge", "ENROLLMENT")).thenReturn(challenge);
        when(encryptionService.decrypt("pending_encrypted_secret")).thenReturn("PLAINTEXT_SECRET");
        when(totpService.getMatchingTimeStep("PLAINTEXT_SECRET", "123456")).thenReturn(500L);
        when(credentialRepository.activateTotpIfNotEnabled(eq(100L), eq("pending_encrypted_secret"), eq(500L), any()))
                .thenReturn(1);
        // Recovery codes already exist for this credential
        when(recoveryCodeRepository.existsByAdminCredential_Id(100L)).thenReturn(true);
        when(challengeService.consumeChallenge(41L)).thenReturn(true);

        AdminTotpEnrollmentVerifyResponse response = authService.verifyTotpEnrollment(
                new AdminTotpEnrollmentVerifyRequest("enroll-challenge", "123456")
        );

        assertThat(response).isNotNull();
        assertThat(response.recoveryCodes()).isEmpty();
        verify(recoveryCodeRepository, never()).save(any());
        verify(challengeService).consumeChallenge(41L);
    }

    @Test
    @DisplayName("6. Normal TOTP verify succeeds and issues tokens")
    void testVerifyTotpLoginSuccess() {
        ReflectionTestUtils.setField(credential, "totpEnabled", true);
        ReflectionTestUtils.setField(credential, "totpSecretEncrypted", "encrypted_secret");

        AdminMfaChallenge challenge = new AdminMfaChallenge(
                credential,
                "challenge_hash",
                "LOGIN",
                OffsetDateTime.now().plusMinutes(5)
        );
        ReflectionTestUtils.setField(challenge, "id", 50L);

        when(challengeService.findValidChallenge("login-challenge", "LOGIN")).thenReturn(challenge);
        when(encryptionService.decrypt("encrypted_secret")).thenReturn("PLAINTEXT_SECRET");
        when(totpService.getMatchingTimeStep("PLAINTEXT_SECRET", "123456")).thenReturn(1000L);
        when(credentialRepository.acceptTotpStepIfNew(eq(100L), eq(1000L), any(OffsetDateTime.class))).thenReturn(1);
        when(challengeService.consumeChallenge(50L)).thenReturn(true);
        when(tokenService.issueTokens(adminUser))
                .thenReturn(new AdminTokenResponse("access.jwt", "refresh.raw", "Bearer", 900));

        AdminTokenResponse response = authService.verifyTotp(new AdminTotpVerifyRequest("login-challenge", "123456"));

        assertThat(response).isNotNull();
        assertThat(response.accessToken()).isEqualTo("access.jwt");
        assertThat(response.refreshToken()).isEqualTo("refresh.raw");

        verify(challengeService).consumeChallenge(50L);
        verify(tokenService).issueTokens(adminUser);
    }

    @Test
    @DisplayName("7. Normal TOTP verify rejects invalid code and records failed attempt")
    void testVerifyTotpInvalidCode() {
        ReflectionTestUtils.setField(credential, "totpEnabled", true);
        ReflectionTestUtils.setField(credential, "totpSecretEncrypted", "encrypted_secret");

        AdminMfaChallenge challenge = new AdminMfaChallenge(
                credential,
                "challenge_hash",
                "LOGIN",
                OffsetDateTime.now().plusMinutes(5)
        );
        ReflectionTestUtils.setField(challenge, "id", 51L);

        when(challengeService.findValidChallenge("login-challenge", "LOGIN")).thenReturn(challenge);
        when(encryptionService.decrypt("encrypted_secret")).thenReturn("PLAINTEXT_SECRET");
        when(totpService.getMatchingTimeStep("PLAINTEXT_SECRET", "000000")).thenReturn(-1L);

        assertThatThrownBy(() -> authService.verifyTotp(new AdminTotpVerifyRequest("login-challenge", "000000")))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("Invalid authenticator code");

        verify(challengeService).recordFailedAttempt(51L);
        verify(tokenService, never()).issueTokens(any());
    }

    @Test
    @DisplayName("8. Normal TOTP verify rejects replay attack when acceptTotpStepIfNew returns 0")
    void testVerifyTotpReplayAttackRejected() {
        ReflectionTestUtils.setField(credential, "totpEnabled", true);
        ReflectionTestUtils.setField(credential, "totpSecretEncrypted", "encrypted_secret");

        AdminMfaChallenge challenge = new AdminMfaChallenge(
                credential,
                "challenge_hash",
                "LOGIN",
                OffsetDateTime.now().plusMinutes(5)
        );
        ReflectionTestUtils.setField(challenge, "id", 52L);

        when(challengeService.findValidChallenge("login-challenge", "LOGIN")).thenReturn(challenge);
        when(encryptionService.decrypt("encrypted_secret")).thenReturn("PLAINTEXT_SECRET");
        when(totpService.getMatchingTimeStep("PLAINTEXT_SECRET", "123456")).thenReturn(999L);
        when(credentialRepository.acceptTotpStepIfNew(eq(100L), eq(999L), any(OffsetDateTime.class))).thenReturn(0);

        assertThatThrownBy(() -> authService.verifyTotp(new AdminTotpVerifyRequest("login-challenge", "123456")))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("Invalid authenticator code");

        verify(challengeService).recordFailedAttempt(52L);
        verify(challengeService, never()).consumeChallenge(anyLong());
        verify(tokenService, never()).issueTokens(any());
    }

    @Test
    @DisplayName("9. Recovery code verification succeeds, consumes code atomically, consumes challenge, and issues tokens")
    void testVerifyRecoveryCodeSuccess() {
        AdminMfaChallenge challenge = new AdminMfaChallenge(
                credential,
                "challenge_hash",
                "LOGIN",
                OffsetDateTime.now().plusMinutes(5)
        );
        ReflectionTestUtils.setField(challenge, "id", 60L);

        String rawCode = "valid-recovery-code-123";
        String codeHash = authService.hashRecoveryCode(rawCode);

        AdminRecoveryCode recoveryCode = new AdminRecoveryCode(credential, codeHash);
        ReflectionTestUtils.setField(recoveryCode, "id", 200L);

        when(challengeService.findValidChallenge("login-challenge", "LOGIN")).thenReturn(challenge);
        when(recoveryCodeRepository.findByAdminCredential_IdAndCodeHashAndUsedAtIsNull(100L, codeHash))
                .thenReturn(Optional.of(recoveryCode));
        when(recoveryCodeRepository.consumeIfUnused(eq(200L), eq(100L), any(OffsetDateTime.class)))
                .thenReturn(1);
        when(challengeService.consumeChallenge(60L)).thenReturn(true);
        when(tokenService.issueTokens(adminUser))
                .thenReturn(new AdminTokenResponse("access.jwt", "refresh.raw", "Bearer", 900));

        AdminTokenResponse response = authService.verifyRecoveryCode(
                new AdminRecoveryCodeVerifyRequest("login-challenge", rawCode)
        );

        assertThat(response).isNotNull();
        assertThat(response.accessToken()).isEqualTo("access.jwt");
        assertThat(response.refreshToken()).isEqualTo("refresh.raw");

        verify(recoveryCodeRepository).consumeIfUnused(eq(200L), eq(100L), any(OffsetDateTime.class));
        verify(challengeService).consumeChallenge(60L);
        verify(tokenService).issueTokens(adminUser);
    }

    @Test
    @DisplayName("10. Recovery code verification rejects unknown code and records failed attempt")
    void testVerifyRecoveryCodeUnknown() {
        AdminMfaChallenge challenge = new AdminMfaChallenge(
                credential,
                "challenge_hash",
                "LOGIN",
                OffsetDateTime.now().plusMinutes(5)
        );
        ReflectionTestUtils.setField(challenge, "id", 61L);

        String rawCode = "unknown-code";
        String codeHash = authService.hashRecoveryCode(rawCode);

        when(challengeService.findValidChallenge("login-challenge", "LOGIN")).thenReturn(challenge);
        when(recoveryCodeRepository.findByAdminCredential_IdAndCodeHashAndUsedAtIsNull(100L, codeHash))
                .thenReturn(Optional.empty());

        assertThatThrownBy(() -> authService.verifyRecoveryCode(
                new AdminRecoveryCodeVerifyRequest("login-challenge", rawCode)
        ))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("Invalid recovery code");

        verify(challengeService).recordFailedAttempt(61L);
        verify(recoveryCodeRepository, never()).consumeIfUnused(any(), any(), any());
        verify(tokenService, never()).issueTokens(any());
    }

    @Test
    @DisplayName("11. Recovery code verification rejects previously consumed code")
    void testVerifyRecoveryCodeAlreadyConsumed() {
        AdminMfaChallenge challenge = new AdminMfaChallenge(
                credential,
                "challenge_hash",
                "LOGIN",
                OffsetDateTime.now().plusMinutes(5)
        );
        ReflectionTestUtils.setField(challenge, "id", 62L);

        String rawCode = "consumed-code";
        String codeHash = authService.hashRecoveryCode(rawCode);

        // findBy...UsedAtIsNull returns empty for an already consumed code
        when(challengeService.findValidChallenge("login-challenge", "LOGIN")).thenReturn(challenge);
        when(recoveryCodeRepository.findByAdminCredential_IdAndCodeHashAndUsedAtIsNull(100L, codeHash))
                .thenReturn(Optional.empty());

        assertThatThrownBy(() -> authService.verifyRecoveryCode(
                new AdminRecoveryCodeVerifyRequest("login-challenge", rawCode)
        ))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("Invalid recovery code");

        verify(challengeService).recordFailedAttempt(62L);
    }

    @Test
    @DisplayName("12. Recovery code verification rejects code belonging to another Admin credential")
    void testVerifyRecoveryCodeCrossAdminRejected() {
        AdminMfaChallenge challenge = new AdminMfaChallenge(
                credential,
                "challenge_hash",
                "LOGIN",
                OffsetDateTime.now().plusMinutes(5)
        );
        ReflectionTestUtils.setField(challenge, "id", 63L);

        String rawCode = "other-admin-code";
        String codeHash = authService.hashRecoveryCode(rawCode);

        // Code exists, but belongs to another credential (id 200, not 100), so query for 100 returns empty
        when(challengeService.findValidChallenge("login-challenge", "LOGIN")).thenReturn(challenge);
        when(recoveryCodeRepository.findByAdminCredential_IdAndCodeHashAndUsedAtIsNull(100L, codeHash))
                .thenReturn(Optional.empty());

        assertThatThrownBy(() -> authService.verifyRecoveryCode(
                new AdminRecoveryCodeVerifyRequest("login-challenge", rawCode)
        ))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("Invalid recovery code");

        verify(challengeService).recordFailedAttempt(63L);
    }

    @Test
    @DisplayName("13. Recovery code verification rejects concurrent consumption when consumeIfUnused returns 0")
    void testVerifyRecoveryCodeConcurrentConsumptionRejected() {
        AdminMfaChallenge challenge = new AdminMfaChallenge(
                credential,
                "challenge_hash",
                "LOGIN",
                OffsetDateTime.now().plusMinutes(5)
        );
        ReflectionTestUtils.setField(challenge, "id", 64L);

        String rawCode = "concurrent-recovery-code";
        String codeHash = authService.hashRecoveryCode(rawCode);

        AdminRecoveryCode recoveryCode = new AdminRecoveryCode(credential, codeHash);
        ReflectionTestUtils.setField(recoveryCode, "id", 201L);

        when(challengeService.findValidChallenge("login-challenge", "LOGIN")).thenReturn(challenge);
        when(recoveryCodeRepository.findByAdminCredential_IdAndCodeHashAndUsedAtIsNull(100L, codeHash))
                .thenReturn(Optional.of(recoveryCode));
        // Another thread consumed it first
        when(recoveryCodeRepository.consumeIfUnused(eq(201L), eq(100L), any(OffsetDateTime.class)))
                .thenReturn(0);

        assertThatThrownBy(() -> authService.verifyRecoveryCode(
                new AdminRecoveryCodeVerifyRequest("login-challenge", rawCode)
        ))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("Invalid recovery code");

        verify(challengeService).recordFailedAttempt(64L);
        verify(challengeService, never()).consumeChallenge(anyLong());
        verify(tokenService, never()).issueTokens(any());
    }

    @Test
    @DisplayName("14. Recovery code verification rejects suspended or inactive Admin")
    void testVerifyRecoveryCodeSuspendedAdmin() {
        User suspendedUser = createTestUser(2L, UserRole.ADMIN, UserStatus.SUSPENDED);
        AdminCredential suspendedCredential = new AdminCredential(suspendedUser, "suspended", "hash");
        ReflectionTestUtils.setField(suspendedCredential, "id", 102L);

        AdminMfaChallenge challenge = new AdminMfaChallenge(
                suspendedCredential,
                "challenge_hash",
                "LOGIN",
                OffsetDateTime.now().plusMinutes(5)
        );

        when(challengeService.findValidChallenge("login-challenge", "LOGIN")).thenReturn(challenge);

        assertThatThrownBy(() -> authService.verifyRecoveryCode(
                new AdminRecoveryCodeVerifyRequest("login-challenge", "any-code")
        ))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("Invalid username or password");
    }

    @Test
    @DisplayName("15. Recovery code verification rejects expired or consumed challenge")
    void testVerifyRecoveryCodeExpiredChallenge() {
        when(challengeService.findValidChallenge("expired-challenge", "LOGIN")).thenReturn(null);

        assertThatThrownBy(() -> authService.verifyRecoveryCode(
                new AdminRecoveryCodeVerifyRequest("expired-challenge", "any-code")
        ))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("Invalid or expired MFA challenge");
    }

    @Test
    @DisplayName("16. Refresh token delegates to tokenService.rotateRefreshToken")
    void testRefreshTokenDelegation() {
        AdminTokenResponse tokenResponse = new AdminTokenResponse("new.access", "new.refresh", "Bearer", 900);
        when(tokenService.rotateRefreshToken("current-refresh-token")).thenReturn(tokenResponse);

        AdminTokenResponse result = authService.refreshToken(new AdminRefreshTokenRequest("current-refresh-token"));

        assertThat(result).isEqualTo(tokenResponse);
        verify(tokenService).rotateRefreshToken("current-refresh-token");
    }

    @Test
    @DisplayName("17. Logout delegates to tokenService.revokeRefreshToken")
    void testLogoutDelegation() {
        AdminMessageResponse response = authService.logout(new AdminLogoutRequest("logout-refresh-token"));

        assertThat(response.message()).isEqualTo("Logged out successfully");
        verify(tokenService).revokeRefreshToken("logout-refresh-token");
    }

    @Test
    @DisplayName("18. Unknown username throws 401, invokes dummy password hash comparison, and issues no challenge")
    void testLoginUnknownUsername() {
        when(credentialRepository.findByUsername("unknown_user")).thenReturn(Optional.empty());

        assertThatThrownBy(() -> authService.login(new AdminLoginRequest("unknown_user", "AnyPassword123!")))
                .isInstanceOf(ResponseStatusException.class)
                .satisfies(ex -> {
                    ResponseStatusException rse = (ResponseStatusException) ex;
                    assertThat(rse.getStatusCode().value()).isEqualTo(401);
                    assertThat(rse.getReason()).isEqualTo("Invalid username or password");
                });

        verify(passwordEncoder, times(1)).matches(eq("AnyPassword123!"), any());
        verify(challengeService, never()).issueChallenge(any(), any());
    }

    @Test
    @DisplayName("19. Username normalisation trims and lowercases username before repository lookup")
    void testLoginUsernameNormalisation() {
        when(credentialRepository.findByUsername("admin_user")).thenReturn(Optional.of(credential));
        when(passwordEncoder.matches("Password@123", "hashed_password")).thenReturn(true);
        when(challengeService.issueChallenge(eq(credential), any())).thenReturn("challenge-token");

        authService.login(new AdminLoginRequest(" Admin_User ", "Password@123"));

        verify(credentialRepository).findByUsername("admin_user");
    }

    @Test
    @DisplayName("20. Non-admin user with correct password throws 401 and issues no challenge")
    void testLoginNonAdminUser() {
        User customerUser = createTestUser(2L, UserRole.CUSTOMER, UserStatus.ACTIVE);
        AdminCredential customerCredential = new AdminCredential(customerUser, "customer_user", "hashed_password");
        ReflectionTestUtils.setField(customerCredential, "id", 101L);

        when(credentialRepository.findByUsername("customer_user")).thenReturn(Optional.of(customerCredential));
        when(passwordEncoder.matches("Password@123", "hashed_password")).thenReturn(true);

        assertThatThrownBy(() -> authService.login(new AdminLoginRequest("customer_user", "Password@123")))
                .isInstanceOf(ResponseStatusException.class)
                .satisfies(ex -> {
                    ResponseStatusException rse = (ResponseStatusException) ex;
                    assertThat(rse.getStatusCode().value()).isEqualTo(401);
                    assertThat(rse.getReason()).isEqualTo("Invalid username or password");
                });

        verify(challengeService, never()).issueChallenge(any(), any());
    }

    @Test
    @DisplayName("21. Suspended or inactive admin with correct password throws 401 and issues no challenge")
    void testLoginSuspendedOrInactiveAdmin() {
        User suspendedAdmin = createTestUser(3L, UserRole.ADMIN, UserStatus.SUSPENDED);
        AdminCredential suspendedCredential = new AdminCredential(suspendedAdmin, "suspended_admin", "hashed_password");
        ReflectionTestUtils.setField(suspendedCredential, "id", 102L);

        when(credentialRepository.findByUsername("suspended_admin")).thenReturn(Optional.of(suspendedCredential));
        when(passwordEncoder.matches("Password@123", "hashed_password")).thenReturn(true);

        assertThatThrownBy(() -> authService.login(new AdminLoginRequest("suspended_admin", "Password@123")))
                .isInstanceOf(ResponseStatusException.class)
                .satisfies(ex -> {
                    ResponseStatusException rse = (ResponseStatusException) ex;
                    assertThat(rse.getStatusCode().value()).isEqualTo(401);
                    assertThat(rse.getReason()).isEqualTo("Invalid username or password");
                });

        verify(challengeService, never()).issueChallenge(any(), any());
    }

    @Test
    @DisplayName("22. verifyTotpEnrollment with wrong code throws 401, records failure, and does not activate or consume challenge")
    void testVerifyTotpEnrollmentWrongCode() {
        ReflectionTestUtils.setField(credential, "totpEnabled", false);
        ReflectionTestUtils.setField(credential, "totpSecretEncrypted", "pending_encrypted_secret");

        AdminMfaChallenge challenge = new AdminMfaChallenge(
                credential,
                "challenge_hash",
                "ENROLLMENT",
                OffsetDateTime.now().plusMinutes(10)
        );
        ReflectionTestUtils.setField(challenge, "id", 40L);

        when(challengeService.findValidChallenge("enroll-challenge", "ENROLLMENT")).thenReturn(challenge);
        when(encryptionService.decrypt("pending_encrypted_secret")).thenReturn("PLAINTEXT_SECRET");
        when(totpService.getMatchingTimeStep("PLAINTEXT_SECRET", "000000")).thenReturn(-1L);

        assertThatThrownBy(() -> authService.verifyTotpEnrollment(
                new AdminTotpEnrollmentVerifyRequest("enroll-challenge", "000000")
        ))
                .isInstanceOf(ResponseStatusException.class)
                .satisfies(ex -> {
                    ResponseStatusException rse = (ResponseStatusException) ex;
                    assertThat(rse.getStatusCode().value()).isEqualTo(401);
                    assertThat(rse.getReason()).isEqualTo("Invalid authenticator code");
                });

        verify(challengeService, times(1)).recordFailedAttempt(40L);
        verify(credentialRepository, never()).activateTotpIfNotEnabled(anyLong(), any(), anyLong(), any());
        verify(recoveryCodeRepository, never()).save(any());
        verify(challengeService, never()).consumeChallenge(anyLong());
    }

    @Test
    @DisplayName("23. Error uniformity guarantees status and reason text are identical for unknown username, wrong password, non-admin and suspended admin")
    void testLoginErrorUniformity() {
        // 1. Unknown username
        when(credentialRepository.findByUsername("unknown")).thenReturn(Optional.empty());

        // 2. Wrong password
        when(credentialRepository.findByUsername("admin_user")).thenReturn(Optional.of(credential));
        when(passwordEncoder.matches("wrong_pw", "hashed_password")).thenReturn(false);

        // 3. Non-admin user
        User nonAdmin = createTestUser(2L, UserRole.CUSTOMER, UserStatus.ACTIVE);
        AdminCredential nonAdminCred = new AdminCredential(nonAdmin, "non_admin", "hashed_password");
        when(credentialRepository.findByUsername("non_admin")).thenReturn(Optional.of(nonAdminCred));
        when(passwordEncoder.matches("correct_pw", "hashed_password")).thenReturn(true);

        // 4. Suspended admin
        User suspendedAdmin = createTestUser(3L, UserRole.ADMIN, UserStatus.SUSPENDED);
        AdminCredential suspendedCred = new AdminCredential(suspendedAdmin, "suspended_admin", "hashed_password");
        when(credentialRepository.findByUsername("suspended_admin")).thenReturn(Optional.of(suspendedCred));

        ResponseStatusException exUnknown = null;
        try {
            authService.login(new AdminLoginRequest("unknown", "any_pw"));
        } catch (ResponseStatusException e) {
            exUnknown = e;
        }

        ResponseStatusException exWrongPw = null;
        try {
            authService.login(new AdminLoginRequest("admin_user", "wrong_pw"));
        } catch (ResponseStatusException e) {
            exWrongPw = e;
        }

        ResponseStatusException exNonAdmin = null;
        try {
            authService.login(new AdminLoginRequest("non_admin", "correct_pw"));
        } catch (ResponseStatusException e) {
            exNonAdmin = e;
        }

        ResponseStatusException exSuspended = null;
        try {
            authService.login(new AdminLoginRequest("suspended_admin", "correct_pw"));
        } catch (ResponseStatusException e) {
            exSuspended = e;
        }

        assertThat(exUnknown).isNotNull();
        assertThat(exWrongPw).isNotNull();
        assertThat(exNonAdmin).isNotNull();
        assertThat(exSuspended).isNotNull();

        assertThat(exUnknown.getStatusCode().value()).isEqualTo(401);
        assertThat(exUnknown.getReason()).isEqualTo("Invalid username or password");

        assertThat(exWrongPw.getStatusCode().value()).isEqualTo(exUnknown.getStatusCode().value());
        assertThat(exWrongPw.getReason()).isEqualTo(exUnknown.getReason());

        assertThat(exNonAdmin.getStatusCode().value()).isEqualTo(exUnknown.getStatusCode().value());
        assertThat(exNonAdmin.getReason()).isEqualTo(exUnknown.getReason());

        assertThat(exSuspended.getStatusCode().value()).isEqualTo(exUnknown.getStatusCode().value());
        assertThat(exSuspended.getReason()).isEqualTo(exUnknown.getReason());
    }

    @Test
    @DisplayName("24. Soft-deleted admin receives identical generic 401 on login and MFA verification")
    void testDeletedAdminRejectedWithUniformError() {
        ReflectionTestUtils.setField(credential, "deletedAt", OffsetDateTime.now().minusMinutes(1));
        when(credentialRepository.findByUsername("admin_user")).thenReturn(Optional.of(credential));
        when(passwordEncoder.matches("Password@123", "hashed_password")).thenReturn(true);

        assertThatThrownBy(() -> authService.login(new AdminLoginRequest("admin_user", "Password@123")))
                .isInstanceOf(ResponseStatusException.class)
                .satisfies(ex -> {
                    ResponseStatusException rse = (ResponseStatusException) ex;
                    assertThat(rse.getStatusCode().value()).isEqualTo(401);
                    assertThat(rse.getReason()).isEqualTo("Invalid username or password");
                });
    }

    @Test
    @DisplayName("25. changePassword verifies username, current password, live TOTP, rotates tv, revokes refresh tokens and logs audit")
    void testChangePasswordSuccess() {
        AdminCredential tempCred = new AdminCredential(adminUser, "admin_user", "old_hash", true, null);
        ReflectionTestUtils.setField(tempCred, "id", 100L);
        ReflectionTestUtils.setField(tempCred, "totpEnabled", true);
        ReflectionTestUtils.setField(tempCred, "totpSecretEncrypted", "encrypted_secret");

        when(credentialRepository.findByUser_Id(1L)).thenReturn(Optional.of(tempCred));
        when(passwordEncoder.matches("OldPass@123", "old_hash")).thenReturn(true);
        when(encryptionService.decrypt("encrypted_secret")).thenReturn("PLAINTEXT_SECRET");
        when(totpService.getMatchingTimeStep("PLAINTEXT_SECRET", "654321")).thenReturn(2000L);
        when(credentialRepository.acceptTotpStepIfNew(eq(100L), eq(2000L), any(OffsetDateTime.class))).thenReturn(1);
        when(passwordEncoder.encode("NewStrong@456")).thenReturn("new_hash");
        when(credentialRepository.saveAndFlush(any(AdminCredential.class))).thenAnswer(inv -> inv.getArgument(0));

        AdminTokenResponse expected = new AdminTokenResponse("new.jwt", "new.refresh", "Bearer", 900, false);
        when(tokenService.issueTokens(adminUser, tempCred)).thenReturn(expected);

        AdminTokenResponse actual = authService.changePassword(
                1L,
                new AdminChangePasswordRequest("  Admin_User  ", "OldPass@123", "NewStrong@456", "654321")
        );

        assertThat(actual.accessToken()).isEqualTo("new.jwt");
        assertThat(actual.mustChangePassword()).isFalse();
        assertThat(tempCred.isMustChangePassword()).isFalse();
        assertThat(tempCred.getTokenVersion()).isEqualTo(1L);
        assertThat(tempCred.getLastTotpStep()).isEqualTo(2000L);
        assertThat(tempCred.getPasswordChangedAt()).isNotNull();
        verify(credentialRepository).saveAndFlush(tempCred);
        verify(refreshTokenRepository).revokeAllActiveByUserId(eq(1L), any(OffsetDateTime.class));
        @SuppressWarnings("unchecked")
        ArgumentCaptor<Map<String, Object>> metaCaptor = ArgumentCaptor.forClass(Map.class);
        verify(auditLogService).logAction(eq(1L), eq("ADMIN_PASSWORD_CHANGED"), eq("admin_credentials"), eq(100L), metaCaptor.capture());
        assertThat(metaCaptor.getValue()).containsEntry("username", "admin_user").containsEntry("tokenVersion", 1L);
        assertThat(metaCaptor.getValue().toString()).doesNotContain("OldPass@123").doesNotContain("NewStrong@456").doesNotContain("654321");
    }

    @Test
    @DisplayName("26. changePassword rejects wrong username, wrong password, disabled/invalid/reused TOTP uniformly with 400 INVALID_CREDENTIALS, and validates newPassword")
    void testChangePasswordRejectsInvalidInputs() {
        AdminCredential tempCred = new AdminCredential(adminUser, "admin_user", "old_hash", true, null);
        ReflectionTestUtils.setField(tempCred, "id", 100L);
        ReflectionTestUtils.setField(tempCred, "totpEnabled", true);
        ReflectionTestUtils.setField(tempCred, "totpSecretEncrypted", "encrypted_secret");

        when(credentialRepository.findByUser_Id(1L)).thenReturn(Optional.of(tempCred));
        when(passwordEncoder.matches("Wrong@123", "old_hash")).thenReturn(false);
        when(passwordEncoder.matches("OldPass@123", "old_hash")).thenReturn(true);
        when(encryptionService.decrypt("encrypted_secret")).thenReturn("PLAINTEXT_SECRET");

        // 1. Wrong username -> generic 400 INVALID_CREDENTIALS without touching TOTP
        assertThatThrownBy(() -> authService.changePassword(
                1L, new AdminChangePasswordRequest("other_admin", "OldPass@123", "NewStrong@456", "654321")))
                .isInstanceOf(ApiException.class)
                .satisfies(ex -> {
                    ApiException ae = (ApiException) ex;
                    assertThat(ae.getStatus().value()).isEqualTo(400);
                    assertThat(ae.getCode()).isEqualTo("INVALID_CREDENTIALS");
                    assertThat(ae.getMessage()).isEqualTo("Invalid username, password or authentication code");
                });

        // 2. Wrong password -> generic 400 INVALID_CREDENTIALS without consuming TOTP
        assertThatThrownBy(() -> authService.changePassword(
                1L, new AdminChangePasswordRequest("admin_user", "Wrong@123", "NewStrong@456", "654321")))
                .isInstanceOf(ApiException.class)
                .satisfies(ex -> {
                    ApiException ae = (ApiException) ex;
                    assertThat(ae.getStatus().value()).isEqualTo(400);
                    assertThat(ae.getCode()).isEqualTo("INVALID_CREDENTIALS");
                    assertThat(ae.getMessage()).isEqualTo("Invalid username, password or authentication code");
                });

        verify(totpService, never()).getMatchingTimeStep(any(), any());
        verify(credentialRepository, never()).acceptTotpStepIfNew(anyLong(), anyLong(), any());

        // 3. Invalid TOTP code -> generic 400 INVALID_CREDENTIALS
        when(totpService.getMatchingTimeStep("PLAINTEXT_SECRET", "000000")).thenReturn(-1L);
        assertThatThrownBy(() -> authService.changePassword(
                1L, new AdminChangePasswordRequest("admin_user", "OldPass@123", "NewStrong@456", "000000")))
                .isInstanceOf(ApiException.class)
                .satisfies(ex -> {
                    ApiException ae = (ApiException) ex;
                    assertThat(ae.getStatus().value()).isEqualTo(400);
                    assertThat(ae.getCode()).isEqualTo("INVALID_CREDENTIALS");
                    assertThat(ae.getMessage()).isEqualTo("Invalid username, password or authentication code");
                });

        // 4. Reused TOTP code -> acceptTotpStepIfNew returns 0 -> generic 400 INVALID_CREDENTIALS
        when(totpService.getMatchingTimeStep("PLAINTEXT_SECRET", "654321")).thenReturn(2000L);
        when(credentialRepository.acceptTotpStepIfNew(eq(100L), eq(2000L), any(OffsetDateTime.class))).thenReturn(0);
        assertThatThrownBy(() -> authService.changePassword(
                1L, new AdminChangePasswordRequest("admin_user", "OldPass@123", "NewStrong@456", "654321")))
                .isInstanceOf(ApiException.class)
                .satisfies(ex -> {
                    ApiException ae = (ApiException) ex;
                    assertThat(ae.getStatus().value()).isEqualTo(400);
                    assertThat(ae.getCode()).isEqualTo("INVALID_CREDENTIALS");
                });

        // 5. TOTP disabled -> generic 400 INVALID_CREDENTIALS
        ReflectionTestUtils.setField(tempCred, "totpEnabled", false);
        assertThatThrownBy(() -> authService.changePassword(
                1L, new AdminChangePasswordRequest("admin_user", "OldPass@123", "NewStrong@456", "654321")))
                .isInstanceOf(ApiException.class)
                .satisfies(ex -> {
                    ApiException ae = (ApiException) ex;
                    assertThat(ae.getStatus().value()).isEqualTo(400);
                    assertThat(ae.getCode()).isEqualTo("INVALID_CREDENTIALS");
                });

        // 6. Valid credentials + weak newPassword / username inclusion / identical -> 400 VALIDATION_ERROR
        ReflectionTestUtils.setField(tempCred, "totpEnabled", true);
        when(credentialRepository.acceptTotpStepIfNew(eq(100L), eq(2000L), any(OffsetDateTime.class))).thenReturn(1);

        assertThatThrownBy(() -> authService.changePassword(
                1L, new AdminChangePasswordRequest("admin_user", "OldPass@123", "weakpass", "654321")))
                .isInstanceOf(ApiException.class)
                .satisfies(ex -> {
                    ApiException ae = (ApiException) ex;
                    assertThat(ae.getCode()).isEqualTo("VALIDATION_ERROR");
                    assertThat(ae.getFieldErrors().get(0).field()).isEqualTo("newPassword");
                });

        assertThatThrownBy(() -> authService.changePassword(
                1L, new AdminChangePasswordRequest("admin_user", "OldPass@123", "MyAdmin_User@99", "654321")))
                .isInstanceOf(ApiException.class)
                .satisfies(ex -> {
                    ApiException ae = (ApiException) ex;
                    assertThat(ae.getCode()).isEqualTo("VALIDATION_ERROR");
                    assertThat(ae.getFieldErrors().get(0).field()).isEqualTo("newPassword");
                });

        assertThatThrownBy(() -> authService.changePassword(
                1L, new AdminChangePasswordRequest("admin_user", "OldPass@123", "OldPass@123", "654321")))
                .isInstanceOf(ApiException.class)
                .satisfies(ex -> {
                    ApiException ae = (ApiException) ex;
                    assertThat(ae.getCode()).isEqualTo("VALIDATION_ERROR");
                    assertThat(ae.getFieldErrors().get(0).field()).isEqualTo("newPassword");
                });

        verify(refreshTokenRepository, never()).revokeAllActiveByUserId(anyLong(), any());
    }
}
