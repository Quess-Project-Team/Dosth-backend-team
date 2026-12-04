package com.dosth.backend.service;

import com.dosth.backend.common.exception.ApiException;
import com.dosth.backend.dto.HelperRegisterRequest;
import com.dosth.backend.dto.UserAuthResponse;
import com.dosth.backend.dto.UserLoginRequest;
import com.dosth.backend.dto.UserSummaryResponse;
import com.dosth.backend.repository.UserAuthRepository;
import com.dosth.backend.repository.UserAuthRepository.LoginAccount;
import com.dosth.backend.repository.UserRegistrationRepository;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class HelperAuthService {

    private static final Logger log = LoggerFactory.getLogger(HelperAuthService.class);

    private final UserRegistrationRepository userRegistrationRepository;
    private final UserAuthRepository userAuthRepository;
    private final UserTokenService userTokenService;
    private final PasswordEncoder passwordEncoder;
    private final String dummyHash;

    public HelperAuthService(
            UserRegistrationRepository userRegistrationRepository,
            UserAuthRepository userAuthRepository,
            UserTokenService userTokenService,
            PasswordEncoder passwordEncoder
    ) {
        this.userRegistrationRepository = userRegistrationRepository;
        this.userAuthRepository = userAuthRepository;
        this.userTokenService = userTokenService;
        this.passwordEncoder = passwordEncoder;
        this.dummyHash = passwordEncoder.encode("dosth-dummy-password-salt");
    }

    @Transactional
    public UserSummaryResponse register(HelperRegisterRequest request) {
        String normalizedUsername = AuthInputNormalizer.normalizeUsername(request.username());
        String normalizedName = AuthInputNormalizer.normalizeName(request.name());
        String normalizedPhone = AuthInputNormalizer.normalizePhone(request.phone());
        AuthInputNormalizer.validatePassword(request.password(), normalizedUsername);

        if (userRegistrationRepository.existsUsername(normalizedUsername)) {
            throw new ApiException(HttpStatus.CONFLICT, "USERNAME_TAKEN", "Username is already taken");
        }
        if (userRegistrationRepository.existsPhone(normalizedPhone)) {
            throw new ApiException(HttpStatus.CONFLICT, "PHONE_ALREADY_REGISTERED", "Phone number is already registered");
        }

        String passwordHash = passwordEncoder.encode(request.password());

        // Service categories are intentionally NOT collected at registration; the KYC form (separate module) adds them after login.
        try {
            Long userId = userRegistrationRepository.insertUser(normalizedPhone, "HELPER");
            userRegistrationRepository.insertHelperProfile(userId, normalizedName);
            userRegistrationRepository.insertCredentials(userId, normalizedUsername, passwordHash);

            return new UserSummaryResponse(
                    userId,
                    normalizedUsername,
                    "HELPER",
                    normalizedName,
                    normalizedPhone,
                    null,
                    "PENDING_APPROVAL"
            );
        } catch (DuplicateKeyException ex) {
            ApiException apiException = RegistrationConflictMapper.toApiException(ex);
            if (apiException != null) {
                throw apiException;
            }
            String constraint = RegistrationConflictMapper.extractConstraint(ex);
            if (constraint != null) {
                log.warn("Registration encountered unexpected unique constraint: {}", constraint);
            } else {
                log.warn("Registration encountered unexpected unique constraint");
            }
            throw new IllegalStateException("Registration failed because of an unexpected database constraint");
        }
    }

    public UserAuthResponse login(UserLoginRequest request) {
        if (request.password() == null || request.password().getBytes(StandardCharsets.UTF_8).length > 72) {
            passwordEncoder.matches("dummy", dummyHash);
            throw new ApiException(HttpStatus.UNAUTHORIZED, "AUTHENTICATION_FAILED", "Invalid username or password");
        }

        String normalizedUsername = request.username() != null
                ? request.username().trim().toLowerCase(Locale.ROOT)
                : "";

        Optional<LoginAccount> opt = userAuthRepository.findLoginAccount(normalizedUsername);
        if (opt.isEmpty() || !"HELPER".equalsIgnoreCase(opt.get().role())) {
            passwordEncoder.matches(request.password(), dummyHash);
            throw new ApiException(HttpStatus.UNAUTHORIZED, "AUTHENTICATION_FAILED", "Invalid username or password");
        }

        LoginAccount account = opt.get();
        if (!passwordEncoder.matches(request.password(), account.passwordHash())) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "AUTHENTICATION_FAILED", "Invalid username or password");
        }

        if (!"ACTIVE".equalsIgnoreCase(account.status())) {
            throw new ApiException(HttpStatus.FORBIDDEN, "ACCOUNT_NOT_ACTIVE", "Account is not active");
        }

        String approvalStatus = account.approvalStatus();
        if (!("PENDING_APPROVAL".equalsIgnoreCase(approvalStatus)
                || "REJECTED".equalsIgnoreCase(approvalStatus)
                || "APPROVED".equalsIgnoreCase(approvalStatus))) {
            throw new ApiException(HttpStatus.FORBIDDEN, "HELPER_ACCOUNT_BLOCKED", "Helper account is blocked");
        }

        return userTokenService.issueTokens(account.userId());
    }
}
