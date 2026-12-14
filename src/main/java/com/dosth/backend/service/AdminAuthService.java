package com.dosth.backend.service;

import com.dosth.backend.common.exception.ApiException;
import com.dosth.backend.dto.AdminChangePasswordRequest;
import com.dosth.backend.dto.AdminLoginRequest;
import com.dosth.backend.dto.AdminLoginResponse;
import com.dosth.backend.dto.AdminLogoutRequest;
import com.dosth.backend.dto.AdminMessageResponse;
import com.dosth.backend.dto.AdminRecoveryCodeVerifyRequest;
import com.dosth.backend.dto.AdminRefreshTokenRequest;
import com.dosth.backend.dto.AdminTokenResponse;
import com.dosth.backend.dto.AdminTotpEnrollmentRequest;
import com.dosth.backend.dto.AdminTotpEnrollmentResponse;
import com.dosth.backend.dto.AdminTotpEnrollmentVerifyRequest;
import com.dosth.backend.dto.AdminTotpEnrollmentVerifyResponse;
import com.dosth.backend.dto.AdminTotpVerifyRequest;
import com.dosth.backend.dto.ApiFieldError;
import com.dosth.backend.entity.AdminCredential;
import com.dosth.backend.entity.AdminMfaChallenge;
import com.dosth.backend.entity.AdminRecoveryCode;
import com.dosth.backend.repository.AdminCredentialRepository;
import com.dosth.backend.repository.AdminRecoveryCodeRepository;
import com.dosth.backend.repository.RefreshTokenRepository;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import com.dosth.backend.service.TotpSecretEncryptionService;
import com.dosth.backend.service.TotpService;
import com.dosth.backend.entity.User;
import com.dosth.backend.entity.UserRole;
import com.dosth.backend.entity.UserStatus;

@Service
public class AdminAuthService {

    private static final SecureRandom SECURE_RANDOM = new SecureRandom();
    private static final int RECOVERY_CODE_BYTES = 16; // 128 bits of entropy
    private static final int RECOVERY_CODE_COUNT = 10;

    private final AdminCredentialRepository credentialRepository;
    private final AdminMfaChallengeService challengeService;
    private final PasswordEncoder passwordEncoder;
    private final TotpService totpService;
    private final TotpSecretEncryptionService encryptionService;
    private final AdminTokenService tokenService;
    private final AdminRecoveryCodeRepository recoveryCodeRepository;
    private final RefreshTokenRepository refreshTokenRepository;
    private final AdminAuditLogService auditLogService;
    private final String dummyPasswordHash;

    public AdminAuthService(
            AdminCredentialRepository credentialRepository,
            AdminMfaChallengeService challengeService,
            PasswordEncoder passwordEncoder,
            TotpService totpService,
            TotpSecretEncryptionService encryptionService,
            AdminTokenService tokenService,
            AdminRecoveryCodeRepository recoveryCodeRepository
    ) {
        this(
                credentialRepository,
                challengeService,
                passwordEncoder,
                totpService,
                encryptionService,
                tokenService,
                recoveryCodeRepository,
                null,
                null
        );
    }

    @Autowired
    public AdminAuthService(
            AdminCredentialRepository credentialRepository,
            AdminMfaChallengeService challengeService,
            PasswordEncoder passwordEncoder,
            TotpService totpService,
            TotpSecretEncryptionService encryptionService,
            AdminTokenService tokenService,
            AdminRecoveryCodeRepository recoveryCodeRepository,
            RefreshTokenRepository refreshTokenRepository,
            AdminAuditLogService auditLogService
    ) {
        this.credentialRepository = credentialRepository;
        this.challengeService = challengeService;
        this.passwordEncoder = passwordEncoder;
        this.totpService = totpService;
        this.encryptionService = encryptionService;
        this.tokenService = tokenService;
        this.recoveryCodeRepository = recoveryCodeRepository;
        this.refreshTokenRepository = refreshTokenRepository;
        this.auditLogService = auditLogService;
        this.dummyPasswordHash = passwordEncoder.encode(UUID.randomUUID().toString());
    }

    // STEP 1: Username and password authentication.
    @Transactional
    public AdminLoginResponse login(AdminLoginRequest request) {

        String normalizedUsername = request.username() != null
                ? request.username().trim().toLowerCase(Locale.ROOT)
                : null;

        Optional<AdminCredential> optionalCredential =
                credentialRepository.findByUsername(normalizedUsername);

        if (optionalCredential.isEmpty()) {
            passwordEncoder.matches(request.password(), dummyPasswordHash);
            throw invalidCredentials();
        }

        AdminCredential credential = optionalCredential.get();

        if (!passwordEncoder.matches(
                request.password(),
                credential.getPasswordHash()
        )) {
            throw invalidCredentials();
        }

        validateActiveAdmin(credential);

        String purpose;
        String nextStep;
        long expiresInSeconds;

        if (credential.isTotpEnabled()) {
            purpose = "LOGIN";
            nextStep = "TOTP_VERIFICATION";
            expiresInSeconds = 300;
        } else {
            purpose = "ENROLLMENT";
            nextStep = "TOTP_ENROLLMENT";
            expiresInSeconds = 600;
        }

        // Issue a short-lived MFA challenge, not an access JWT.
        String challenge = challengeService.issueChallenge(
                credential,
                purpose
        );

        return new AdminLoginResponse(
                challenge,
                nextStep,
                expiresInSeconds
        );
    }

    // STEP 2: Generate TOTP enrollment details.
    @Transactional
    public AdminTotpEnrollmentResponse startTotpEnrollment(
            AdminTotpEnrollmentRequest request
    ) {

        AdminMfaChallenge challenge =
                challengeService.findValidChallenge(
                        request.challenge(),
                        "ENROLLMENT"
                );

        if (challenge == null) {
            throw invalidChallenge();
        }

        AdminCredential credential = challenge.getAdminCredential();

        validateActiveAdmin(credential);

        if (credential.isTotpEnabled()) {
            throw invalidChallenge();
        }

        String encryptedSecret = credential.getTotpSecretEncrypted();
        String secret;

        if (encryptedSecret == null) {

            // Generate a new secret for initial enrollment.
            secret = totpService.generateSecret();

            // Encrypt the secret before database storage.
            encryptedSecret = encryptionService.encrypt(secret);

            int stored = credentialRepository.storePendingTotpSecretIfAbsent(
                    credential.getId(),
                    encryptedSecret,
                    OffsetDateTime.now()
            );

            if (stored != 1) {
                throw invalidChallenge();
            }

        } else {

            // Reuse the existing pending secret if setup is retried.
            secret = encryptionService.decrypt(encryptedSecret);
        }

        // Do not consume the enrollment challenge here.
        // The same challenge is required for TOTP verification.

        String otpAuthUri = totpService.generateOtpAuthUri(
                "DOSTH",
                credential.getUsername(),
                secret
        );

        return new AdminTotpEnrollmentResponse(
                secret,
                otpAuthUri,
                "VERIFY_TOTP"
        );
    }

    // STEP 3: Verify the first TOTP, activate enrollment, and generate initial recovery codes.
    @Transactional
    public AdminTotpEnrollmentVerifyResponse verifyTotpEnrollment(
            AdminTotpEnrollmentVerifyRequest request
    ) {

        AdminMfaChallenge challenge =
                challengeService.findValidChallenge(
                        request.challenge(),
                        "ENROLLMENT"
                );

        if (challenge == null) {
            throw invalidChallenge();
        }

        AdminCredential credential = challenge.getAdminCredential();

        validateActiveAdmin(credential);

        if (credential.isTotpEnabled()
                || credential.getTotpSecretEncrypted() == null) {
            throw invalidChallenge();
        }

        String encryptedSecret = credential.getTotpSecretEncrypted();

        String secret = encryptionService.decrypt(encryptedSecret);

        // Find the exact TOTP time-step matching the submitted code.
        long matchingStep = totpService.getMatchingTimeStep(
                secret,
                request.code()
        );

        if (matchingStep < 0) {

            // Record the failed attempt in a separate transaction.
            challengeService.recordFailedAttempt(challenge.getId());

            throw new ResponseStatusException(
                    HttpStatus.UNAUTHORIZED,
                    "Invalid authenticator code"
            );
        }

        // Activate TOTP only if the pending encrypted secret still matches.
        int activated = credentialRepository.activateTotpIfNotEnabled(
                credential.getId(),
                encryptedSecret,
                matchingStep,
                OffsetDateTime.now()
        );

        if (activated != 1) {
            throw invalidChallenge();
        }

        // Generate initial recovery codes only if NO recovery code records exist for this Admin.
        List<String> rawRecoveryCodes = Collections.emptyList();
        if (!recoveryCodeRepository.existsByAdminCredential_Id(credential.getId())) {
            rawRecoveryCodes = generateAndPersistRecoveryCodes(credential);
        }

        // Consume the challenge only after successful TOTP verification and code generation.
        if (!challengeService.consumeChallenge(challenge.getId())) {
            throw invalidChallenge();
        }

        return new AdminTotpEnrollmentVerifyResponse(
                "TOTP enrollment completed successfully",
                rawRecoveryCodes
        );
    }

    // STEP 4: Normal login TOTP verification and initial token issuance.
    @Transactional
    public AdminTokenResponse verifyTotp(AdminTotpVerifyRequest request) {

        AdminMfaChallenge challenge =
                challengeService.findValidChallenge(
                        request.challenge(),
                        "LOGIN"
                );

        if (challenge == null) {
            throw invalidChallenge();
        }

        AdminCredential credential = challenge.getAdminCredential();

        validateActiveAdmin(credential);

        if (!credential.isTotpEnabled()
                || credential.getTotpSecretEncrypted() == null) {
            throw invalidChallenge();
        }

        if (matchAndAcceptTotpStep(credential, request.code(), OffsetDateTime.now()) < 0) {
            challengeService.recordFailedAttempt(challenge.getId());

            throw new ResponseStatusException(
                    HttpStatus.UNAUTHORIZED,
                    "Invalid authenticator code"
            );
        }

        // Consume the login challenge atomically.
        if (!challengeService.consumeChallenge(challenge.getId())) {
            throw invalidChallenge();
        }

        // Issue access token and refresh token only after successful verification.
        return tokenService.issueTokens(credential.getUser());
    }

    // STEP 5: Recovery code verification during normal login.
    @Transactional
    public AdminTokenResponse verifyRecoveryCode(AdminRecoveryCodeVerifyRequest request) {

        AdminMfaChallenge challenge =
                challengeService.findValidChallenge(
                        request.challenge(),
                        "LOGIN"
                );

        if (challenge == null) {
            throw invalidChallenge();
        }

        AdminCredential credential = challenge.getAdminCredential();

        validateActiveAdmin(credential);

        String codeHash = hashRecoveryCode(request.recoveryCode());

        // Locate the matching unused recovery code belonging to this Admin credential.
        Optional<AdminRecoveryCode> matchingCode =
                recoveryCodeRepository.findByAdminCredential_IdAndCodeHashAndUsedAtIsNull(
                        credential.getId(),
                        codeHash
                );

        if (matchingCode.isEmpty()) {
            challengeService.recordFailedAttempt(challenge.getId());

            throw new ResponseStatusException(
                    HttpStatus.UNAUTHORIZED,
                    "Invalid recovery code"
            );
        }

        // Atomically consume the recovery code with credential ownership verification.
        int consumed = recoveryCodeRepository.consumeIfUnused(
                matchingCode.get().getId(),
                credential.getId(),
                OffsetDateTime.now()
        );

        if (consumed != 1) {
            challengeService.recordFailedAttempt(challenge.getId());

            throw new ResponseStatusException(
                    HttpStatus.UNAUTHORIZED,
                    "Invalid recovery code"
            );
        }

        // Atomically consume the login challenge within the same transaction.
        if (!challengeService.consumeChallenge(challenge.getId())) {
            throw invalidChallenge();
        }

        // Issue access token and refresh token only after successful recovery verification.
        return tokenService.issueTokens(credential.getUser());
    }

    // Change password for authenticated admin, requiring username + currentPassword + live TOTP re-auth.
    @Transactional
    public AdminTokenResponse changePassword(Long userId, AdminChangePasswordRequest request) {
        if (userId == null) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "ACCOUNT_INACTIVE", "Admin account is not active");
        }

        AdminCredential credential = credentialRepository.findByUser_Id(userId)
                .orElseThrow(() -> new ApiException(
                        HttpStatus.UNAUTHORIZED,
                        "ACCOUNT_INACTIVE",
                        "Admin account is not active"
                ));

        User user = credential.getUser();
        if (credential.isDeleted()
                || user == null
                || user.getRole() != UserRole.ADMIN
                || user.getStatus() != UserStatus.ACTIVE) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "ACCOUNT_INACTIVE", "Admin account is not active");
        }

        String normalizedUsername = request.username() != null
                ? request.username().trim().toLowerCase(Locale.ROOT)
                : "";
        boolean usernameMatches = credential.getUsername().equals(normalizedUsername);
        boolean passwordMatches = passwordEncoder.matches(request.currentPassword(), credential.getPasswordHash());
        if (!usernameMatches || !passwordMatches) {
            throw invalidChangePasswordCredentials();
        }

        OffsetDateTime now = OffsetDateTime.now();
        if (!credential.isTotpEnabled()
                || credential.getTotpSecretEncrypted() == null
                || matchAndAcceptTotpStep(credential, request.totpCode(), now) < 0) {
            throw invalidChangePasswordCredentials();
        }

        AuthInputNormalizer.validatePassword(request.newPassword(), credential.getUsername(), "newPassword");

        if (request.newPassword().equals(request.currentPassword())) {
            throw new ApiException(
                    HttpStatus.BAD_REQUEST,
                    "VALIDATION_ERROR",
                    "Request validation failed",
                    List.of(new ApiFieldError("newPassword", "New password must differ from current password"))
            );
        }

        String newPasswordHash = passwordEncoder.encode(request.newPassword());
        credential.rotatePassword(newPasswordHash, now);
        credential = credentialRepository.saveAndFlush(credential);

        if (refreshTokenRepository != null) {
            refreshTokenRepository.revokeAllActiveByUserId(userId, now);
        }

        if (auditLogService != null) {
            auditLogService.logAction(
                    userId,
                    "ADMIN_PASSWORD_CHANGED",
                    "admin_credentials",
                    credential.getId(),
                    Map.of(
                            "username", credential.getUsername(),
                            "tokenVersion", credential.getTokenVersion()
                    )
            );
        }

        return tokenService.issueTokens(user, credential);
    }

    private long matchAndAcceptTotpStep(AdminCredential credential, String submittedCode, OffsetDateTime now) {
        if (!credential.isTotpEnabled() || credential.getTotpSecretEncrypted() == null) {
            return -1L;
        }
        String secret = encryptionService.decrypt(credential.getTotpSecretEncrypted());
        long matchingStep = totpService.getMatchingTimeStep(secret, submittedCode);
        if (matchingStep < 0) {
            return -1L;
        }
        int accepted = credentialRepository.acceptTotpStepIfNew(
                credential.getId(),
                matchingStep,
                now
        );
        if (accepted != 1) {
            return -1L;
        }
        credential.recordLastTotpStep(matchingStep);
        return matchingStep;
    }

    private ApiException invalidChangePasswordCredentials() {
        return new ApiException(
                HttpStatus.BAD_REQUEST,
                "INVALID_CREDENTIALS",
                "Invalid username, password or authentication code"
        );
    }

    // Refresh token rotation.
    @Transactional
    public AdminTokenResponse refreshToken(AdminRefreshTokenRequest request) {
        return tokenService.rotateRefreshToken(request.refreshToken());
    }

    // Refresh token revocation (logout).
    @Transactional
    public AdminMessageResponse logout(AdminLogoutRequest request) {
        tokenService.revokeRefreshToken(request.refreshToken());
        return new AdminMessageResponse("Logged out successfully");
    }

    // Generate 10 cryptographically random recovery codes and persist only their SHA-256 hashes.
    private List<String> generateAndPersistRecoveryCodes(AdminCredential credential) {
        List<String> rawCodes = new ArrayList<>(RECOVERY_CODE_COUNT);

        for (int i = 0; i < RECOVERY_CODE_COUNT; i++) {
            byte[] entropy = new byte[RECOVERY_CODE_BYTES];
            SECURE_RANDOM.nextBytes(entropy);

            String rawCode = Base64.getUrlEncoder()
                    .withoutPadding()
                    .encodeToString(entropy);

            String codeHash = hashRecoveryCode(rawCode);

            AdminRecoveryCode recoveryCode = new AdminRecoveryCode(credential, codeHash);
            recoveryCodeRepository.save(recoveryCode);

            rawCodes.add(rawCode);
        }

        return Collections.unmodifiableList(rawCodes);
    }

    // Hash recovery code using SHA-256.
    public String hashRecoveryCode(String rawCode) {
        if (rawCode == null || rawCode.isBlank()) {
            throw new IllegalArgumentException("Recovery code cannot be blank");
        }

        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(rawCode.trim().getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hash);
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 algorithm is unavailable", exception);
        }
    }

    // Validate Admin role, active status, and non-deleted credentials.
    private void validateActiveAdmin(AdminCredential credential) {

        User user = credential != null ? credential.getUser() : null;
        if (credential == null
                || credential.isDeleted()
                || user == null
                || user.getRole() != UserRole.ADMIN
                || user.getStatus() != UserStatus.ACTIVE) {
            throw invalidCredentials();
        }
    }

    // Generic authentication failure response.
    private ResponseStatusException invalidCredentials() {
        return new ResponseStatusException(
                HttpStatus.UNAUTHORIZED,
                "Invalid username or password"
        );
    }

    // Generic MFA challenge failure response.
    private ResponseStatusException invalidChallenge() {
        return new ResponseStatusException(
                HttpStatus.UNAUTHORIZED,
                "Invalid or expired MFA challenge"
        );
    }
}
