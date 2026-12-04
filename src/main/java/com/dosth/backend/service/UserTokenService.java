package com.dosth.backend.service;

import com.dosth.backend.common.exception.ApiException;
import com.dosth.backend.dto.UserAuthResponse;
import com.dosth.backend.dto.UserSummaryResponse;
import com.dosth.backend.entity.RefreshToken;
import com.dosth.backend.entity.User;
import com.dosth.backend.repository.RefreshTokenRepository;
import com.dosth.backend.repository.UserAuthRepository;
import com.dosth.backend.repository.UserAuthRepository.LoginAccount;
import com.dosth.backend.repository.UserRepository;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

@Service
public class UserTokenService {

    private static final SecureRandom SECURE_RANDOM = new SecureRandom();
    private static final int REFRESH_TOKEN_BYTES = 32;

    private final RefreshTokenRepository refreshTokenRepository;
    private final UserRepository userRepository;
    private final UserAuthRepository userAuthRepository;
    private final JwtEncoder jwtEncoder;
    private final String issuer;
    private final String appAudience;
    private final long accessTokenExpirationSeconds;
    private final long refreshTokenExpirationSeconds;

    public UserTokenService(
            RefreshTokenRepository refreshTokenRepository,
            UserRepository userRepository,
            UserAuthRepository userAuthRepository,
            JwtEncoder jwtEncoder,
            @Value("${jwt.issuer}") String issuer,
            @Value("${jwt.app-audience:dosth-app}") String appAudience,
            @Value("${jwt.access-token-expiration:900}") long accessTokenExpirationSeconds,
            @Value("${jwt.refresh-token-expiration:604800}") long refreshTokenExpirationSeconds
    ) {
        this.refreshTokenRepository = refreshTokenRepository;
        this.userRepository = userRepository;
        this.userAuthRepository = userAuthRepository;
        this.jwtEncoder = jwtEncoder;
        this.issuer = issuer;
        this.appAudience = appAudience;
        this.accessTokenExpirationSeconds = accessTokenExpirationSeconds;
        this.refreshTokenExpirationSeconds = refreshTokenExpirationSeconds;
    }

    @Transactional
    public UserAuthResponse issueTokens(Long userId) {
        LoginAccount account = userAuthRepository.findAccountSummary(userId)
                .orElseThrow(() -> new ApiException(HttpStatus.UNAUTHORIZED, "AUTHENTICATION_FAILED", "Account not found"));

        validateEligibleUser(account);

        User user = userRepository.findById(userId)
                .orElseThrow(() -> new ApiException(HttpStatus.UNAUTHORIZED, "AUTHENTICATION_FAILED", "User entity not found"));

        String accessToken = generateAccessToken(account.userId(), account.role());
        String rawRefreshToken = createAndPersistRefreshToken(user);
        UserSummaryResponse userSummary = buildUserSummary(account);

        return new UserAuthResponse(
                accessToken,
                rawRefreshToken,
                "Bearer",
                accessTokenExpirationSeconds,
                userSummary
        );
    }

    @Transactional
    public UserAuthResponse rotateRefreshToken(String rawRefreshToken) {
        if (rawRefreshToken == null || rawRefreshToken.isBlank()) {
            throw invalidRefreshToken();
        }

        String tokenHash = hashToken(rawRefreshToken);
        OffsetDateTime now = OffsetDateTime.now();

        RefreshToken existingToken = refreshTokenRepository.findByTokenHash(tokenHash)
                .orElseThrow(this::invalidRefreshToken);

        if (!existingToken.isActive()) {
            throw invalidRefreshToken();
        }

        Long userId = existingToken.getUser().getId();
        LoginAccount account = userAuthRepository.findAccountSummary(userId)
                .orElseThrow(this::invalidRefreshToken);

        // Validate user before revoking the token (so admin refresh token remains valid for admin endpoints)
        if (!("CUSTOMER".equalsIgnoreCase(account.role()) || "HELPER".equalsIgnoreCase(account.role()))) {
            throw invalidRefreshToken();
        }
        if (!"ACTIVE".equalsIgnoreCase(account.status())) {
            throw invalidRefreshToken();
        }
        if ("HELPER".equalsIgnoreCase(account.role())) {
            String approval = account.approvalStatus();
            if (!("PENDING_APPROVAL".equalsIgnoreCase(approval)
                    || "REJECTED".equalsIgnoreCase(approval)
                    || "APPROVED".equalsIgnoreCase(approval))) {
                throw invalidRefreshToken();
            }
        }

        int updatedRows = refreshTokenRepository.revokeIfActive(
                existingToken.getId(),
                now,
                now
        );

        if (updatedRows != 1) {
            throw invalidRefreshToken();
        }

        String newAccessToken = generateAccessToken(account.userId(), account.role());
        String newRawRefreshToken = createAndPersistRefreshToken(existingToken.getUser());
        UserSummaryResponse userSummary = buildUserSummary(account);

        return new UserAuthResponse(
                newAccessToken,
                newRawRefreshToken,
                "Bearer",
                accessTokenExpirationSeconds,
                userSummary
        );
    }

    @Transactional
    public void revokeRefreshToken(String rawRefreshToken) {
        if (rawRefreshToken == null || rawRefreshToken.isBlank()) {
            throw invalidRefreshToken();
        }

        String tokenHash = hashToken(rawRefreshToken);
        OffsetDateTime now = OffsetDateTime.now();

        RefreshToken existingToken = refreshTokenRepository.findByTokenHash(tokenHash)
                .orElseThrow(this::invalidRefreshToken);

        if (!existingToken.isActive()) {
            throw invalidRefreshToken();
        }

        Long userId = existingToken.getUser().getId();
        LoginAccount account = userAuthRepository.findAccountSummary(userId)
                .orElseThrow(this::invalidRefreshToken);

        if (!("CUSTOMER".equalsIgnoreCase(account.role()) || "HELPER".equalsIgnoreCase(account.role()))) {
            throw invalidRefreshToken();
        }

        int updatedRows = refreshTokenRepository.revokeIfActive(
                existingToken.getId(),
                now,
                now
        );

        if (updatedRows != 1) {
            throw invalidRefreshToken();
        }
    }

    private String generateAccessToken(Long userId, String role) {
        Instant now = Instant.now();
        Instant expiresAt = now.plusSeconds(accessTokenExpirationSeconds);

        JwtClaimsSet claims = JwtClaimsSet.builder()
                .issuer(issuer)
                .subject(userId.toString())
                .audience(List.of(appAudience))
                .issuedAt(now)
                .expiresAt(expiresAt)
                .claim("token_type", "access")
                .claim("roles", List.of(role.toUpperCase()))
                .build();

        JwsHeader header = JwsHeader.with(MacAlgorithm.HS256).build();
        JwtEncoderParameters parameters = JwtEncoderParameters.from(header, claims);

        return jwtEncoder.encode(parameters).getTokenValue();
    }

    private String createAndPersistRefreshToken(User user) {
        byte[] randomBytes = new byte[REFRESH_TOKEN_BYTES];
        SECURE_RANDOM.nextBytes(randomBytes);

        String rawToken = Base64.getUrlEncoder()
                .withoutPadding()
                .encodeToString(randomBytes);

        String tokenHash = hashToken(rawToken);
        OffsetDateTime expiresAt = OffsetDateTime.now()
                .plusSeconds(refreshTokenExpirationSeconds);

        RefreshToken refreshToken = new RefreshToken(user, tokenHash, expiresAt);
        refreshTokenRepository.save(refreshToken);

        return rawToken;
    }

    private String hashToken(String rawToken) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(rawToken.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hash);
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 algorithm is unavailable", exception);
        }
    }

    private void validateEligibleUser(LoginAccount account) {
        if (!("CUSTOMER".equalsIgnoreCase(account.role()) || "HELPER".equalsIgnoreCase(account.role()))) {
            throw new ApiException(HttpStatus.FORBIDDEN, "FORBIDDEN", "User role is not authorized");
        }
        if (!"ACTIVE".equalsIgnoreCase(account.status())) {
            throw new ApiException(HttpStatus.FORBIDDEN, "ACCOUNT_NOT_ACTIVE", "Account is not active");
        }
        if ("HELPER".equalsIgnoreCase(account.role())) {
            String approval = account.approvalStatus();
            if (!("PENDING_APPROVAL".equalsIgnoreCase(approval)
                    || "REJECTED".equalsIgnoreCase(approval)
                    || "APPROVED".equalsIgnoreCase(approval))) {
                throw new ApiException(HttpStatus.FORBIDDEN, "HELPER_ACCOUNT_BLOCKED", "Helper account is blocked");
            }
        }
    }

    private UserSummaryResponse buildUserSummary(LoginAccount account) {
        return new UserSummaryResponse(
                account.userId(),
                account.username(),
                account.role(),
                account.name(),
                account.phone(),
                "CUSTOMER".equalsIgnoreCase(account.role()) ? account.email() : null,
                "HELPER".equalsIgnoreCase(account.role()) ? account.approvalStatus() : null
        );
    }

    private ResponseStatusException invalidRefreshToken() {
        return new ResponseStatusException(
                HttpStatus.UNAUTHORIZED,
                "Invalid, expired or revoked refresh token"
        );
    }
}
