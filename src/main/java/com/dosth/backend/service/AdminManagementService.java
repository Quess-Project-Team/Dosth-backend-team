package com.dosth.backend.service;

import com.dosth.backend.common.exception.ApiException;
import com.dosth.backend.dto.AdminAccountPageResponse;
import com.dosth.backend.dto.AdminAccountSummaryResponse;
import com.dosth.backend.dto.AdminCreateRequest;
import com.dosth.backend.dto.AdminCreateResponse;
import com.dosth.backend.dto.AdminTempPasswordResetResponse;
import com.dosth.backend.dto.ApiFieldError;
import com.dosth.backend.entity.AdminCredential;
import com.dosth.backend.entity.User;
import com.dosth.backend.entity.UserStatus;
import com.dosth.backend.repository.AdminCredentialRepository;
import com.dosth.backend.repository.AdminManagementRepository;
import com.dosth.backend.repository.AdminManagementRepository.LockedAdminRow;
import com.dosth.backend.repository.AdminMfaChallengeRepository;
import com.dosth.backend.repository.RefreshTokenRepository;
import com.dosth.backend.repository.UserRepository;
import java.security.SecureRandom;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class AdminManagementService {

    private static final SecureRandom SECURE_RANDOM = new SecureRandom();
    private static final int TEMP_PASSWORD_LENGTH = 16;
    private static final int MAX_PHONE_ATTEMPTS = 10;
    private static final String ACTIVE_USERNAME_INDEX = "uq_admin_credentials_active_username";

    // Exclude ambiguous characters (0, O, o, 1, l, I)
    private static final String UPPER = "ABCDEFGHJKLMNPQRSTUVWXYZ";
    private static final String LOWER = "abcdefghijkmnpqrstuvwxyz";
    private static final String DIGITS = "23456789";
    private static final String SPECIAL = "!@#$%^&*-_+=?";
    private static final String ALL_PASSWORD_CHARS = UPPER + LOWER + DIGITS + SPECIAL;

    private final AdminManagementRepository managementRepository;
    private final UserRepository userRepository;
    private final AdminCredentialRepository credentialRepository;
    private final RefreshTokenRepository refreshTokenRepository;
    private final AdminMfaChallengeRepository mfaChallengeRepository;
    private final AdminCredentialProvisioningService provisioningService;
    private final PasswordEncoder passwordEncoder;
    private final AdminAuditLogService auditLogService;

    public AdminManagementService(
            AdminManagementRepository managementRepository,
            UserRepository userRepository,
            AdminCredentialRepository credentialRepository,
            RefreshTokenRepository refreshTokenRepository,
            AdminMfaChallengeRepository mfaChallengeRepository,
            AdminCredentialProvisioningService provisioningService,
            PasswordEncoder passwordEncoder,
            AdminAuditLogService auditLogService
    ) {
        this.managementRepository = managementRepository;
        this.userRepository = userRepository;
        this.credentialRepository = credentialRepository;
        this.refreshTokenRepository = refreshTokenRepository;
        this.mfaChallengeRepository = mfaChallengeRepository;
        this.provisioningService = provisioningService;
        this.passwordEncoder = passwordEncoder;
        this.auditLogService = auditLogService;
    }

    @Transactional
    public AdminCreateResponse createAdmin(Long actorUserId, AdminCreateRequest request) {
        String normalizedUsername;
        try {
            normalizedUsername = provisioningService.normalizeAndValidateUsername(
                    request != null ? request.username() : null
            );
        } catch (IllegalArgumentException ex) {
            throw new ApiException(
                    HttpStatus.BAD_REQUEST,
                    "VALIDATION_ERROR",
                    "Request validation failed",
                    List.of(new ApiFieldError("username", ex.getMessage()))
            );
        }

        if (credentialRepository.findByUsername(normalizedUsername).isPresent()) {
            throw new ApiException(HttpStatus.CONFLICT, "USERNAME_TAKEN", "Username is already taken");
        }

        Long newUserId = allocateAdminUserRow();
        String temporaryPassword = generateTemporaryPassword(normalizedUsername);
        String passwordHash = passwordEncoder.encode(temporaryPassword);

        User userRef = userRepository.getReferenceById(newUserId);
        AdminCredential credential = new AdminCredential(
                userRef,
                normalizedUsername,
                passwordHash,
                true,
                actorUserId
        );

        AdminCredential saved;
        try {
            saved = credentialRepository.saveAndFlush(credential);
        } catch (DataIntegrityViolationException ex) {
            if (isUsernameConflict(ex)) {
                throw new ApiException(HttpStatus.CONFLICT, "USERNAME_TAKEN", "Username is already taken");
            }
            throw ex;
        }

        auditLogService.logAction(
                actorUserId,
                "ADMIN_CREATED",
                "admin_credentials",
                saved.getId(),
                Map.of("targetUserId", newUserId, "username", normalizedUsername)
        );

        return new AdminCreateResponse(
                newUserId,
                normalizedUsername,
                UserStatus.ACTIVE.name(),
                true,
                saved.getCreatedAt(),
                temporaryPassword
        );
    }

    @Transactional(readOnly = true)
    public AdminAccountPageResponse listAdmins(
            Long currentAdminUserId,
            int page,
            int size,
            String status,
            String q,
            boolean includeDeleted
    ) {
        String normalizedStatus = null;
        if (status != null && !status.isBlank()) {
            normalizedStatus = status.trim().toUpperCase(Locale.ROOT);
            if (!"ACTIVE".equals(normalizedStatus) && !"DEACTIVATED".equals(normalizedStatus)) {
                throw new ApiException(
                        HttpStatus.BAD_REQUEST,
                        "VALIDATION_ERROR",
                        "Request validation failed",
                        List.of(new ApiFieldError("status", "Status must be ACTIVE or DEACTIVATED"))
                );
            }
        }
        return managementRepository.findAdmins(normalizedStatus, q, includeDeleted, currentAdminUserId, page, size);
    }

    @Transactional
    public AdminAccountSummaryResponse deactivateAdmin(Long actorUserId, Long targetUserId) {
        if (Objects.equals(actorUserId, targetUserId)) {
            throw new ApiException(
                    HttpStatus.CONFLICT,
                    "ADMIN_SELF_ACTION_FORBIDDEN",
                    "Administrators cannot deactivate their own account"
            );
        }

        List<LockedAdminRow> locked = managementRepository.lockAllAdminRowsOrdered();
        LockedAdminRow target = findTargetOrThrow(locked, targetUserId);

        if (target.deletedAt() != null) {
            throw new ApiException(
                    HttpStatus.CONFLICT,
                    "ADMIN_ALREADY_DELETED",
                    "Admin account has already been deleted"
            );
        }
        if (!"ACTIVE".equalsIgnoreCase(target.status())) {
            throw new ApiException(
                    HttpStatus.CONFLICT,
                    "ADMIN_ALREADY_INACTIVE",
                    "Admin account is already deactivated"
            );
        }

        long activeNonDeleted = countActiveNonDeleted(locked);
        if (activeNonDeleted <= 1) {
            throw new ApiException(
                    HttpStatus.CONFLICT,
                    "LAST_ACTIVE_ADMIN_PROTECTED",
                    "Cannot deactivate the last active admin account"
            );
        }

        OffsetDateTime now = OffsetDateTime.now();
        User targetUser = loadUserOrThrow(targetUserId);
        targetUser.changeStatus(UserStatus.DEACTIVATED);
        userRepository.saveAndFlush(targetUser);

        AdminCredential targetCred = loadCredentialOrThrow(targetUserId);
        targetCred.bumpTokenVersion(now);
        credentialRepository.saveAndFlush(targetCred);

        refreshTokenRepository.revokeAllActiveByUserId(targetUserId, now);
        mfaChallengeRepository.deleteOpenChallengesByCredentialId(targetCred.getId());

        auditLogService.logAction(
                actorUserId,
                "ADMIN_DEACTIVATED",
                "admin_credentials",
                targetCred.getId(),
                Map.of("targetUserId", targetUserId, "username", targetCred.getUsername())
        );

        return managementRepository.findSummaryByUserId(targetUserId, actorUserId)
                .orElseThrow(() -> adminNotFound());
    }

    @Transactional
    public AdminAccountSummaryResponse reactivateAdmin(Long actorUserId, Long targetUserId) {
        if (Objects.equals(actorUserId, targetUserId)) {
            throw new ApiException(
                    HttpStatus.CONFLICT,
                    "ADMIN_SELF_ACTION_FORBIDDEN",
                    "Administrators cannot reactivate their own account"
            );
        }

        List<LockedAdminRow> locked = managementRepository.lockAllAdminRowsOrdered();
        LockedAdminRow target = findTargetOrThrow(locked, targetUserId);

        if (target.deletedAt() != null) {
            throw new ApiException(
                    HttpStatus.CONFLICT,
                    "ADMIN_ALREADY_DELETED",
                    "Deleted admin accounts cannot be reactivated"
            );
        }
        if ("ACTIVE".equalsIgnoreCase(target.status())) {
            throw new ApiException(
                    HttpStatus.CONFLICT,
                    "ADMIN_ALREADY_ACTIVE",
                    "Admin account is already active"
            );
        }

        User targetUser = loadUserOrThrow(targetUserId);
        targetUser.changeStatus(UserStatus.ACTIVE);
        userRepository.saveAndFlush(targetUser);

        auditLogService.logAction(
                actorUserId,
                "ADMIN_REACTIVATED",
                "admin_credentials",
                target.credentialId(),
                Map.of("targetUserId", targetUserId, "username", target.username())
        );

        return managementRepository.findSummaryByUserId(targetUserId, actorUserId)
                .orElseThrow(() -> adminNotFound());
    }

    @Transactional
    public void deleteAdmin(Long actorUserId, Long targetUserId) {
        if (Objects.equals(actorUserId, targetUserId)) {
            throw new ApiException(
                    HttpStatus.CONFLICT,
                    "ADMIN_SELF_ACTION_FORBIDDEN",
                    "Administrators cannot delete their own account"
            );
        }

        List<LockedAdminRow> locked = managementRepository.lockAllAdminRowsOrdered();
        LockedAdminRow target = findTargetOrThrow(locked, targetUserId);

        if (target.deletedAt() != null) {
            throw new ApiException(
                    HttpStatus.CONFLICT,
                    "ADMIN_ALREADY_DELETED",
                    "Admin account has already been deleted"
            );
        }

        if ("ACTIVE".equalsIgnoreCase(target.status()) && countActiveNonDeleted(locked) <= 1) {
            throw new ApiException(
                    HttpStatus.CONFLICT,
                    "LAST_ACTIVE_ADMIN_PROTECTED",
                    "Cannot delete the last active admin account"
            );
        }

        OffsetDateTime now = OffsetDateTime.now();
        User targetUser = loadUserOrThrow(targetUserId);
        targetUser.changeStatus(UserStatus.DEACTIVATED);
        userRepository.saveAndFlush(targetUser);

        AdminCredential targetCred = loadCredentialOrThrow(targetUserId);
        targetCred.softDelete(actorUserId, now);
        credentialRepository.saveAndFlush(targetCred);

        refreshTokenRepository.revokeAllActiveByUserId(targetUserId, now);
        mfaChallengeRepository.deleteOpenChallengesByCredentialId(targetCred.getId());

        auditLogService.logAction(
                actorUserId,
                "ADMIN_DELETED",
                "admin_credentials",
                targetCred.getId(),
                Map.of("targetUserId", targetUserId, "username", targetCred.getUsername())
        );
    }

    @Transactional
    public AdminTempPasswordResetResponse resetTemporaryPassword(Long actorUserId, Long targetUserId) {
        if (Objects.equals(actorUserId, targetUserId)) {
            throw new ApiException(
                    HttpStatus.CONFLICT,
                    "ADMIN_SELF_ACTION_FORBIDDEN",
                    "Administrators cannot reset their own password via admin management"
            );
        }

        List<LockedAdminRow> locked = managementRepository.lockAllAdminRowsOrdered();
        LockedAdminRow target = findTargetOrThrow(locked, targetUserId);

        if (target.deletedAt() != null) {
            throw new ApiException(
                    HttpStatus.CONFLICT,
                    "ADMIN_ALREADY_DELETED",
                    "Admin account has already been deleted"
            );
        }

        String temporaryPassword = generateTemporaryPassword(target.username());
        String passwordHash = passwordEncoder.encode(temporaryPassword);

        OffsetDateTime now = OffsetDateTime.now();
        AdminCredential targetCred = loadCredentialOrThrow(targetUserId);
        targetCred.resetTemporaryPassword(passwordHash, now);
        credentialRepository.saveAndFlush(targetCred);

        refreshTokenRepository.revokeAllActiveByUserId(targetUserId, now);
        mfaChallengeRepository.deleteOpenChallengesByCredentialId(targetCred.getId());

        auditLogService.logAction(
                actorUserId,
                "ADMIN_TEMP_PASSWORD_RESET",
                "admin_credentials",
                targetCred.getId(),
                Map.of("targetUserId", targetUserId, "username", targetCred.getUsername())
        );

        return new AdminTempPasswordResetResponse(
                targetUserId,
                targetCred.getUsername(),
                temporaryPassword,
                true
        );
    }

    private Long allocateAdminUserRow() {
        for (int attempt = 0; attempt < MAX_PHONE_ATTEMPTS; attempt++) {
            String placeholderPhone = generatePlaceholderPhone();
            var insertedId = managementRepository.insertAdminUserIfPhoneAvailable(placeholderPhone);
            if (insertedId.isPresent()) {
                return insertedId.get();
            }
        }
        throw new IllegalStateException("Unable to allocate unique placeholder phone for new admin");
    }

    private String generatePlaceholderPhone() {
        StringBuilder sb = new StringBuilder(18);
        sb.append("+0");
        for (int i = 0; i < 16; i++) {
            sb.append(SECURE_RANDOM.nextInt(10));
        }
        return sb.toString();
    }

    String generateTemporaryPassword(String normalizedUsername) {
        for (int attempt = 0; attempt < 20; attempt++) {
            char[] chars = new char[TEMP_PASSWORD_LENGTH];
            chars[0] = UPPER.charAt(SECURE_RANDOM.nextInt(UPPER.length()));
            chars[1] = LOWER.charAt(SECURE_RANDOM.nextInt(LOWER.length()));
            chars[2] = DIGITS.charAt(SECURE_RANDOM.nextInt(DIGITS.length()));
            chars[3] = SPECIAL.charAt(SECURE_RANDOM.nextInt(SPECIAL.length()));
            for (int i = 4; i < TEMP_PASSWORD_LENGTH; i++) {
                chars[i] = ALL_PASSWORD_CHARS.charAt(SECURE_RANDOM.nextInt(ALL_PASSWORD_CHARS.length()));
            }
            for (int i = TEMP_PASSWORD_LENGTH - 1; i > 0; i--) {
                int j = SECURE_RANDOM.nextInt(i + 1);
                char tmp = chars[i];
                chars[i] = chars[j];
                chars[j] = tmp;
            }
            String candidate = new String(chars);
            if (normalizedUsername != null && !normalizedUsername.isBlank()
                    && candidate.toLowerCase(Locale.ROOT).contains(normalizedUsername.toLowerCase(Locale.ROOT))) {
                continue;
            }
            try {
                AuthInputNormalizer.validatePassword(candidate, normalizedUsername);
                return candidate;
            } catch (ApiException ignored) {
                // Retry generation on policy mismatch
            }
        }
        throw new IllegalStateException("Unable to generate policy-compliant temporary password");
    }

    private LockedAdminRow findTargetOrThrow(List<LockedAdminRow> lockedRows, Long targetUserId) {
        return lockedRows.stream()
                .filter(row -> Objects.equals(row.userId(), targetUserId))
                .findFirst()
                .orElseThrow(this::adminNotFound);
    }

    private long countActiveNonDeleted(List<LockedAdminRow> lockedRows) {
        return lockedRows.stream()
                .filter(row -> "ACTIVE".equalsIgnoreCase(row.status()) && row.deletedAt() == null)
                .count();
    }

    private User loadUserOrThrow(Long userId) {
        return userRepository.findById(userId).orElseThrow(this::adminNotFound);
    }

    private AdminCredential loadCredentialOrThrow(Long userId) {
        return credentialRepository.findByUser_Id(userId).orElseThrow(this::adminNotFound);
    }

    private ApiException adminNotFound() {
        return new ApiException(HttpStatus.NOT_FOUND, "ADMIN_NOT_FOUND", "Admin account not found");
    }

    private boolean isUsernameConflict(DataIntegrityViolationException ex) {
        String constraint = RegistrationConflictMapper.extractConstraint(ex);
        if (ACTIVE_USERNAME_INDEX.equalsIgnoreCase(constraint)) {
            return true;
        }
        Throwable root = ex;
        while (root.getCause() != null) {
            root = root.getCause();
        }
        String msg = root.getMessage();
        return msg != null && msg.toLowerCase(Locale.ROOT).contains(ACTIVE_USERNAME_INDEX);
    }
}
