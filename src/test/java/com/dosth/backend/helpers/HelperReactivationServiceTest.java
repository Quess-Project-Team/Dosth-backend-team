package com.dosth.backend.helpers;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.dosth.backend.dto.HelperDirectoryItemResponse;
import com.dosth.backend.entity.HelperApprovalStatus;
import com.dosth.backend.entity.User;
import com.dosth.backend.entity.UserRole;
import com.dosth.backend.entity.UserStatus;
import com.dosth.backend.repository.HelperManagementRepository;
import com.dosth.backend.repository.UserRepository;
import com.dosth.backend.service.HelperDirectoryService;
import com.dosth.backend.service.HelperManagementService;
import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

@ExtendWith(MockitoExtension.class)
class HelperReactivationServiceTest {

    @Mock private HelperManagementRepository managementRepository;
    @Mock private HelperDirectoryService directoryService;
    @Mock private UserRepository userRepository;
    @InjectMocks private HelperManagementService service;

    @Test
    void reactivatesApprovedDeactivatedHelperAndAudits() {
        stubActiveAdmin(1L);
        when(managementRepository.lockHelper(42L)).thenReturn(Optional.of(
                new HelperManagementRepository.LockedHelper("Test Helper", "helpers/42.png", "DEACTIVATED", "APPROVED")));
        HelperDirectoryItemResponse expected = item(42L, HelperApprovalStatus.APPROVED, UserStatus.ACTIVE);
        when(directoryService.getHelper(42L)).thenReturn(expected);

        HelperDirectoryItemResponse actual = service.reactivateHelper(42L, "1");

        assertThat(actual.accountStatus()).isEqualTo(UserStatus.ACTIVE);
        assertThat(actual.approvalStatus()).isEqualTo(HelperApprovalStatus.APPROVED);
        verify(managementRepository).reactivateAccount(eq(42L), any(OffsetDateTime.class));
        verify(managementRepository).recordAudit(1L, "HELPER_REACTIVATED", 42L);
    }

    @Test
    void reactivatingAlreadyActiveApprovedHelperIsIdempotentWithoutAudit() {
        stubActiveAdmin(1L);
        when(managementRepository.lockHelper(42L)).thenReturn(Optional.of(
                new HelperManagementRepository.LockedHelper("Test Helper", null, "ACTIVE", "APPROVED")));
        HelperDirectoryItemResponse expected = item(42L, HelperApprovalStatus.APPROVED, UserStatus.ACTIVE);
        when(directoryService.getHelper(42L)).thenReturn(expected);

        HelperDirectoryItemResponse actual = service.reactivateHelper(42L, "1");

        assertThat(actual.accountStatus()).isEqualTo(UserStatus.ACTIVE);
        verify(managementRepository, never()).reactivateAccount(any(), any());
        verify(managementRepository, never()).recordAudit(any(), any(), any());
    }

    @ParameterizedTest
    @ValueSource(strings = {"PENDING_APPROVAL", "REJECTED", "SUSPENDED"})
    void rejectsNonApprovedHelpers(String approvalStatus) {
        stubActiveAdmin(1L);
        when(managementRepository.lockHelper(42L)).thenReturn(Optional.of(
                new HelperManagementRepository.LockedHelper("Test Helper", null, "DEACTIVATED", approvalStatus)));

        assertThatThrownBy(() -> service.reactivateHelper(42L, "1"))
                .isInstanceOfSatisfying(ResponseStatusException.class, ex -> {
                    assertThat(ex.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
                    assertThat(ex.getReason()).isEqualTo("Only approved helpers can be reactivated");
                });

        verify(managementRepository, never()).reactivateAccount(any(), any());
        verify(managementRepository, never()).recordAudit(any(), any(), any());
        verifyNoInteractions(directoryService);
    }

    @Test
    void rejectsApprovedSuspendedAccountWithoutBypassingSuspension() {
        stubActiveAdmin(1L);
        when(managementRepository.lockHelper(42L)).thenReturn(Optional.of(
                new HelperManagementRepository.LockedHelper("Test Helper", null, "SUSPENDED", "APPROVED")));

        assertThatThrownBy(() -> service.reactivateHelper(42L, "1"))
                .isInstanceOfSatisfying(ResponseStatusException.class, ex -> {
                    assertThat(ex.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
                    assertThat(ex.getReason()).isEqualTo("Only deactivated helpers can be reactivated");
                });

        verify(managementRepository, never()).reactivateAccount(any(), any());
        verify(managementRepository, never()).recordAudit(any(), any(), any());
        verifyNoInteractions(directoryService);
    }

    @Test
    void throwsNotFoundForMissingHelper() {
        stubActiveAdmin(1L);
        when(managementRepository.lockHelper(999L)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.reactivateHelper(999L, "1"))
                .isInstanceOfSatisfying(ResponseStatusException.class, ex ->
                        assertThat(ex.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND));

        verify(managementRepository, never()).reactivateAccount(any(), any());
        verify(managementRepository, never()).recordAudit(any(), any(), any());
    }

    @Test
    void deniesInactiveOrMissingAdminBeforeLockingHelper() {
        when(userRepository.findById(99L)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.reactivateHelper(42L, "99"))
                .isInstanceOfSatisfying(ResponseStatusException.class, ex ->
                        assertThat(ex.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN));

        verifyNoInteractions(managementRepository, directoryService);
    }

    private void stubActiveAdmin(long adminId) {
        User admin = mock(User.class);
        when(userRepository.findById(adminId)).thenReturn(Optional.of(admin));
        when(admin.getRole()).thenReturn(UserRole.ADMIN);
        when(admin.getStatus()).thenReturn(UserStatus.ACTIVE);
    }

    private HelperDirectoryItemResponse item(long id, HelperApprovalStatus approval, UserStatus status) {
        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);
        return new HelperDirectoryItemResponse(
                id, "Test Helper", "+919900000001", null, approval,
                BigDecimal.ZERO, 0, BigDecimal.ZERO, now, now, now, status, 0L, List.of(), null
        );
    }
}
