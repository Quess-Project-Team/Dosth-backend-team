package com.dosth.backend.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.dosth.backend.common.exception.ApiException;
import com.dosth.backend.dto.AdminAccountPageResponse;
import com.dosth.backend.dto.AdminAccountSummaryResponse;
import com.dosth.backend.dto.AdminActorRef;
import com.dosth.backend.dto.AdminCreateRequest;
import com.dosth.backend.dto.AdminCreateResponse;
import com.dosth.backend.dto.AdminTempPasswordResetResponse;
import com.dosth.backend.entity.AdminCredential;
import com.dosth.backend.entity.User;
import com.dosth.backend.entity.UserRole;
import com.dosth.backend.entity.UserStatus;
import com.dosth.backend.repository.AdminCredentialRepository;
import com.dosth.backend.repository.AdminManagementRepository;
import com.dosth.backend.repository.AdminManagementRepository.LockedAdminRow;
import com.dosth.backend.repository.AdminMfaChallengeRepository;
import com.dosth.backend.repository.RefreshTokenRepository;
import com.dosth.backend.repository.UserRepository;
import com.dosth.backend.service.AdminAuditLogService;
import com.dosth.backend.service.AdminCredentialProvisioningService;
import com.dosth.backend.service.AdminManagementService;
import com.dosth.backend.service.AuthInputNormalizer;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.MockitoAnnotations;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.util.ReflectionTestUtils;

class AdminManagementServiceTest {

    @Mock
    private AdminManagementRepository managementRepository;

    @Mock
    private UserRepository userRepository;

    @Mock
    private AdminCredentialRepository credentialRepository;

    @Mock
    private RefreshTokenRepository refreshTokenRepository;

    @Mock
    private AdminMfaChallengeRepository mfaChallengeRepository;

    @Mock
    private PasswordEncoder passwordEncoder;

    @Mock
    private AdminAuditLogService auditLogService;

    private AdminManagementService managementService;

    @BeforeEach
    void setUp() {
        MockitoAnnotations.openMocks(this);
        AdminCredentialProvisioningService provisioningService = new AdminCredentialProvisioningService(
                userRepository,
                credentialRepository,
                passwordEncoder
        );
        managementService = new AdminManagementService(
                managementRepository,
                userRepository,
                credentialRepository,
                refreshTokenRepository,
                mfaChallengeRepository,
                provisioningService,
                passwordEncoder,
                auditLogService
        );
    }

    @Test
    @DisplayName("createAdmin normalizes username, retries placeholder phone collision, generates safe temp password, and audits without secrets")
    void createAdminSuccessAndPhoneCollisionRetry() {
        when(credentialRepository.findByUsername("ops_user")).thenReturn(Optional.empty());
        ArgumentCaptor<String> phoneCaptor = ArgumentCaptor.forClass(String.class);
        when(managementRepository.insertAdminUserIfPhoneAvailable(phoneCaptor.capture()))
                .thenReturn(Optional.empty())
                .thenReturn(Optional.of(2002L));

        User newUser = testUser(2002L, "+0123456789012345", UserStatus.ACTIVE);
        when(userRepository.getReferenceById(2002L)).thenReturn(newUser);
        when(passwordEncoder.encode(any())).thenReturn("$2a$12$encodedHash");
        when(credentialRepository.saveAndFlush(any(AdminCredential.class))).thenAnswer(inv -> {
            AdminCredential c = inv.getArgument(0);
            ReflectionTestUtils.setField(c, "id", 55L);
            return c;
        });

        AdminCreateResponse response = managementService.createAdmin(1001L, new AdminCreateRequest("  Ops_User "));

        assertThat(response.userId()).isEqualTo(2002L);
        assertThat(response.username()).isEqualTo("ops_user");
        assertThat(response.status()).isEqualTo("ACTIVE");
        assertThat(response.mustChangePassword()).isTrue();
        assertThat(response.temporaryPassword()).hasSize(16);
        assertThat(response.temporaryPassword()).doesNotContain("0", "O", "o", "1", "l", "I");
        AuthInputNormalizer.validatePassword(response.temporaryPassword(), "ops_user");

        verify(managementRepository, times(2)).insertAdminUserIfPhoneAvailable(any());
        assertThat(phoneCaptor.getAllValues()).allSatisfy(p -> assertThat(p).matches("^\\+0[0-9]{16}$"));

        @SuppressWarnings("unchecked")
        ArgumentCaptor<Map<String, Object>> auditMeta = ArgumentCaptor.forClass(Map.class);
        verify(auditLogService).logAction(eq(1001L), eq("ADMIN_CREATED"), eq("admin_credentials"), eq(55L), auditMeta.capture());
        assertThat(auditMeta.getValue().toString()).doesNotContain(response.temporaryPassword()).doesNotContain("$2a$12$encodedHash");
    }

    @Test
    @DisplayName("createAdmin rejects invalid usernames, duplicate usernames, and concurrent unique index races")
    void createAdminValidationAndConflictChecks() {
        assertThatThrownBy(() -> managementService.createAdmin(1001L, new AdminCreateRequest("ab")))
                .isInstanceOf(ApiException.class)
                .satisfies(ex -> {
                    ApiException ae = (ApiException) ex;
                    assertThat(ae.getCode()).isEqualTo("VALIDATION_ERROR");
                    assertThat(ae.getFieldErrors().get(0).field()).isEqualTo("username");
                });

        when(credentialRepository.findByUsername("taken_admin"))
                .thenReturn(Optional.of(new AdminCredential(testUser(99L, "+0123", UserStatus.ACTIVE), "taken_admin", "h")));
        assertThatThrownBy(() -> managementService.createAdmin(1001L, new AdminCreateRequest("taken_admin")))
                .isInstanceOf(ApiException.class)
                .satisfies(ex -> assertThat(((ApiException) ex).getCode()).isEqualTo("USERNAME_TAKEN"));

        when(credentialRepository.findByUsername("race_admin")).thenReturn(Optional.empty());
        when(managementRepository.insertAdminUserIfPhoneAvailable(any())).thenReturn(Optional.of(3003L));
        when(userRepository.getReferenceById(3003L)).thenReturn(testUser(3003L, "+0123", UserStatus.ACTIVE));
        when(passwordEncoder.encode(any())).thenReturn("hash");
        when(credentialRepository.saveAndFlush(any(AdminCredential.class)))
                .thenThrow(new DataIntegrityViolationException("duplicate key violates uq_admin_credentials_active_username"));

        assertThatThrownBy(() -> managementService.createAdmin(1001L, new AdminCreateRequest("race_admin")))
                .isInstanceOf(ApiException.class)
                .satisfies(ex -> assertThat(((ApiException) ex).getCode()).isEqualTo("USERNAME_TAKEN"));
    }

    @Test
    @DisplayName("listAdmins validates status filter and delegates paging params")
    void listAdminsValidatesStatusFilter() {
        assertThatThrownBy(() -> managementService.listAdmins(1001L, 0, 20, "SUSPENDED", null, false))
                .isInstanceOf(ApiException.class)
                .satisfies(ex -> assertThat(((ApiException) ex).getCode()).isEqualTo("VALIDATION_ERROR"));

        AdminAccountPageResponse page = new AdminAccountPageResponse(
                List.of(new AdminAccountSummaryResponse(
                        1001L, "ops", "ACTIVE", false, true,
                        OffsetDateTime.now(), new AdminActorRef(1L, "root"), null, true
                )),
                0, 20, 1, 1, true, true
        );
        when(managementRepository.findAdmins("ACTIVE", "ops", false, 1001L, 0, 20)).thenReturn(page);
        assertThat(managementService.listAdmins(1001L, 0, 20, "active", "ops", false)).isEqualTo(page);
    }

    @Test
    @DisplayName("self-actions and unknown targets return exact 409/404 without mutating state")
    void selfActionAndNotFoundGuards() {
        for (Runnable action : List.<Runnable>of(
                () -> managementService.deactivateAdmin(10L, 10L),
                () -> managementService.reactivateAdmin(10L, 10L),
                () -> managementService.deleteAdmin(10L, 10L),
                () -> managementService.resetTemporaryPassword(10L, 10L)
        )) {
            assertThatThrownBy(action::run)
                    .isInstanceOf(ApiException.class)
                    .satisfies(ex -> {
                        ApiException ae = (ApiException) ex;
                        assertThat(ae.getStatus().value()).isEqualTo(409);
                        assertThat(ae.getCode()).isEqualTo("ADMIN_SELF_ACTION_FORBIDDEN");
                    });
        }

        when(managementRepository.lockAllAdminRowsOrdered()).thenReturn(List.of(
                new LockedAdminRow(10L, "ACTIVE", 1L, "actor", null)
        ));

        for (Runnable action : List.<Runnable>of(
                () -> managementService.deactivateAdmin(10L, 999L),
                () -> managementService.reactivateAdmin(10L, 999L),
                () -> managementService.deleteAdmin(10L, 999L),
                () -> managementService.resetTemporaryPassword(10L, 999L)
        )) {
            assertThatThrownBy(action::run)
                    .isInstanceOf(ApiException.class)
                    .satisfies(ex -> {
                        ApiException ae = (ApiException) ex;
                        assertThat(ae.getStatus().value()).isEqualTo(404);
                        assertThat(ae.getCode()).isEqualTo("ADMIN_NOT_FOUND");
                    });
        }
    }

    @Test
    @DisplayName("state conflict guards and last-active-admin protection block invalid transitions")
    void stateConflictsAndLastActiveAdminGuards() {
        when(managementRepository.lockAllAdminRowsOrdered()).thenReturn(List.of(
                new LockedAdminRow(10L, "DEACTIVATED", 1L, "actor_inactive", null),
                new LockedAdminRow(20L, "ACTIVE", 2L, "only_active", null),
                new LockedAdminRow(30L, "DEACTIVATED", 3L, "inactive_target", null),
                new LockedAdminRow(40L, "DEACTIVATED", 4L, "deleted_target", OffsetDateTime.now())
        ));

        assertThatThrownBy(() -> managementService.deactivateAdmin(10L, 20L))
                .isInstanceOf(ApiException.class)
                .satisfies(ex -> assertThat(((ApiException) ex).getCode()).isEqualTo("LAST_ACTIVE_ADMIN_PROTECTED"));

        assertThatThrownBy(() -> managementService.deleteAdmin(10L, 20L))
                .isInstanceOf(ApiException.class)
                .satisfies(ex -> assertThat(((ApiException) ex).getCode()).isEqualTo("LAST_ACTIVE_ADMIN_PROTECTED"));

        assertThatThrownBy(() -> managementService.deactivateAdmin(10L, 30L))
                .isInstanceOf(ApiException.class)
                .satisfies(ex -> assertThat(((ApiException) ex).getCode()).isEqualTo("ADMIN_ALREADY_INACTIVE"));

        assertThatThrownBy(() -> managementService.reactivateAdmin(10L, 20L))
                .isInstanceOf(ApiException.class)
                .satisfies(ex -> assertThat(((ApiException) ex).getCode()).isEqualTo("ADMIN_ALREADY_ACTIVE"));

        for (Runnable action : List.<Runnable>of(
                () -> managementService.deactivateAdmin(10L, 40L),
                () -> managementService.reactivateAdmin(10L, 40L),
                () -> managementService.deleteAdmin(10L, 40L),
                () -> managementService.resetTemporaryPassword(10L, 40L)
        )) {
            assertThatThrownBy(action::run)
                    .isInstanceOf(ApiException.class)
                    .satisfies(ex -> assertThat(((ApiException) ex).getCode()).isEqualTo("ADMIN_ALREADY_DELETED"));
        }

        verify(userRepository, never()).saveAndFlush(any());
        verify(auditLogService, never()).logAction(anyLong(), any(), any(), anyLong(), any());
    }

    @Test
    @DisplayName("resetTemporaryPassword preserves TOTP enrollment and passwordChangedAt, rotates tv, revokes tokens, and deletes MFA challenges")
    void resetPasswordPreservesTotpAndRotatesTokens() {
        when(managementRepository.lockAllAdminRowsOrdered()).thenReturn(List.of(
                new LockedAdminRow(10L, "ACTIVE", 1L, "actor", null),
                new LockedAdminRow(20L, "ACTIVE", 2L, "target_admin", null)
        ));
        User targetUser = testUser(20L, "+0999", UserStatus.ACTIVE);
        AdminCredential targetCred = new AdminCredential(targetUser, "target_admin", "old_hash", false, 10L);
        OffsetDateTime priorChangedAt = OffsetDateTime.now().minusDays(3);
        ReflectionTestUtils.setField(targetCred, "id", 2L);
        ReflectionTestUtils.setField(targetCred, "totpEnabled", true);
        ReflectionTestUtils.setField(targetCred, "totpSecretEncrypted", "enc_secret");
        ReflectionTestUtils.setField(targetCred, "passwordChangedAt", priorChangedAt);

        when(credentialRepository.findByUser_Id(20L)).thenReturn(Optional.of(targetCred));
        when(passwordEncoder.encode(any())).thenReturn("$2a$12$newTempHash");
        when(credentialRepository.saveAndFlush(any(AdminCredential.class))).thenAnswer(inv -> inv.getArgument(0));

        AdminTempPasswordResetResponse res = managementService.resetTemporaryPassword(10L, 20L);

        assertThat(res.userId()).isEqualTo(20L);
        assertThat(res.username()).isEqualTo("target_admin");
        assertThat(res.mustChangePassword()).isTrue();
        assertThat(res.temporaryPassword()).hasSize(16);
        assertThat(targetCred.isMustChangePassword()).isTrue();
        assertThat(targetCred.getTokenVersion()).isEqualTo(1L);
        assertThat(targetCred.isTotpEnabled()).isTrue();
        assertThat(targetCred.getTotpSecretEncrypted()).isEqualTo("enc_secret");
        assertThat(targetCred.getPasswordChangedAt()).isEqualTo(priorChangedAt);
        verify(refreshTokenRepository).revokeAllActiveByUserId(eq(20L), any(OffsetDateTime.class));
        verify(mfaChallengeRepository).deleteOpenChallengesByCredentialId(2L);
        verify(auditLogService).logAction(
                eq(10L), eq("ADMIN_TEMP_PASSWORD_RESET"), eq("admin_credentials"), eq(2L),
                eq(Map.of("targetUserId", 20L, "username", "target_admin"))
        );
    }

    private User testUser(Long id, String phone, UserStatus status) {
        try {
            var constructor = User.class.getDeclaredConstructor();
            constructor.setAccessible(true);
            User u = constructor.newInstance();
            ReflectionTestUtils.setField(u, "id", id);
            ReflectionTestUtils.setField(u, "phone", phone);
            ReflectionTestUtils.setField(u, "role", UserRole.ADMIN);
            ReflectionTestUtils.setField(u, "status", status);
            return u;
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }
}
