package com.dosth.backend.service;

import com.dosth.backend.dto.AdminTokenResponse;
import com.dosth.backend.entity.AdminCredential;
import com.dosth.backend.entity.RefreshToken;
import com.dosth.backend.repository.AdminCredentialRepository;
import com.dosth.backend.repository.RefreshTokenRepository;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;

import org.springframework.beans.factory.annotation.Autowired;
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

import com.dosth.backend.entity.User;
import com.dosth.backend.entity.UserRole;
import com.dosth.backend.entity.UserStatus;

@Service
public class AdminTokenService {

    private static final SecureRandom SECURE_RANDOM = new SecureRandom();
    private static final int REFRESH_TOKEN_BYTES = 32;

    private final RefreshTokenRepository refreshTokenRepository;
    private final AdminCredentialRepository credentialRepository;
    private final JwtEncoder jwtEncoder;
    private final String issuer;
    private final String audience;
    private final long accessTokenExpirationSeconds;
    private final long refreshTokenExpirationSeconds;

    public AdminTokenService(
            RefreshTokenRepository refreshTokenRepository,
            JwtEncoder jwtEncoder,
            String issuer,
            String audience,
            long accessTokenExpirationSeconds,
            long refreshTokenExpirationSeconds
    ) {
        this(
                refreshTokenRepository,
                null,
                jwtEncoder,
                issuer,
                audience,
                accessTokenExpirationSeconds,
                refreshTokenExpirationSeconds
        );
    }

    @Autowired
    public AdminTokenService(
            RefreshTokenRepository refreshTokenRepository,
            AdminCredentialRepository credentialRepository,
            JwtEncoder jwtEncoder,
            @Value("${jwt.issuer}") String issuer,
            @Value("${jwt.audience}") String audience,
            @Value("${jwt.access-token-expiration:900}") long accessTokenExpirationSeconds,
            @Value("${jwt.refresh-token-expiration:604800}") long refreshTokenExpirationSeconds
    ) {
        this.refreshTokenRepository = refreshTokenRepository;
        this.credentialRepository = credentialRepository;
        this.jwtEncoder = jwtEncoder;
        this.issuer = issuer;
        this.audience = audience;
        this.accessTokenExpirationSeconds = accessTokenExpirationSeconds;
        this.refreshTokenExpirationSeconds = refreshTokenExpirationSeconds;
    }

    // Issue initial token pair after successful authentication.
    @Transactional
    public AdminTokenResponse issueTokens(User user) {
        validateAdminUser(user);
        AdminCredential credential = loadActiveCredentialOrNull(user);
        return issueTokensInternal(user, credential);
    }

    // Issue fresh token pair using the already-loaded credential (e.g. inside password change tx).
    @Transactional
    public AdminTokenResponse issueTokens(User user, AdminCredential credential) {
        validateAdminUser(user);
        if (credential != null && credential.isDeleted()) {
            throw inactiveAdmin();
        }
        return issueTokensInternal(user, credential);
    }

    private AdminTokenResponse issueTokensInternal(User user, AdminCredential credential) {
        long tokenVersion = credential != null ? credential.getTokenVersion() : 0L;
        boolean mustChangePassword = credential != null && credential.isMustChangePassword();

        String accessToken = generateAccessToken(user, tokenVersion, mustChangePassword);
        String rawRefreshToken = createAndPersistRefreshToken(user);

        return new AdminTokenResponse(
                accessToken,
                rawRefreshToken,
                "Bearer",
                accessTokenExpirationSeconds,
                mustChangePassword
        );
    }

    // Rotate refresh token atomically and issue a new access token.
    @Transactional
    public AdminTokenResponse rotateRefreshToken(String rawRefreshToken) {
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

        User user = existingToken.getUser();
        validateAdminUser(user);
        AdminCredential credential = loadActiveCredentialOrNull(user);

        // Atomic conditional revocation to prevent concurrent reuse.
        int updatedRows = refreshTokenRepository.revokeIfActive(
                existingToken.getId(),
                now,
                now
        );

        if (updatedRows != 1) {
            throw invalidRefreshToken();
        }

        long tokenVersion = credential != null ? credential.getTokenVersion() : 0L;
        boolean mustChangePassword = credential != null && credential.isMustChangePassword();

        String newAccessToken = generateAccessToken(user, tokenVersion, mustChangePassword);
        String newRawRefreshToken = createAndPersistRefreshToken(user);

        return new AdminTokenResponse(
                newAccessToken,
                newRawRefreshToken,
                "Bearer",
                accessTokenExpirationSeconds,
                mustChangePassword
        );
    }

    // Revoke refresh token upon logout.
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

        User user = existingToken.getUser();
        if (user == null || user.getRole() != UserRole.ADMIN) {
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

    // Generate signed access JWT using configured JwtEncoder.
    public String generateAccessToken(User user) {
        AdminCredential credential = loadActiveCredentialOrNull(user);
        long tokenVersion = credential != null ? credential.getTokenVersion() : 0L;
        boolean mustChangePassword = credential != null && credential.isMustChangePassword();
        return generateAccessToken(user, tokenVersion, mustChangePassword);
    }

    public String generateAccessToken(
            User user,
            long tokenVersion,
            boolean mustChangePassword
    ) {
        Instant now = Instant.now();
        Instant expiresAt = now.plusSeconds(accessTokenExpirationSeconds);

        JwtClaimsSet claims = JwtClaimsSet.builder()
                .issuer(issuer)
                .subject(user.getId().toString())
                .audience(List.of(audience))
                .issuedAt(now)
                .expiresAt(expiresAt)
                .claim("token_type", "access")
                .claim("roles", List.of(UserRole.ADMIN.name()))
                .claim("tv", tokenVersion)
                .claim("pwd_change_required", mustChangePassword)
                .build();

        JwsHeader header = JwsHeader.with(MacAlgorithm.HS256).build();
        JwtEncoderParameters parameters = JwtEncoderParameters.from(header, claims);

        return jwtEncoder.encode(parameters).getTokenValue();
    }

    // Generate cryptographically secure refresh token and persist only its SHA-256 hash.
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

    // Hash raw token using SHA-256.
    public String hashToken(String rawToken) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(rawToken.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hash);
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 algorithm is unavailable", exception);
        }
    }

    private AdminCredential loadActiveCredentialOrNull(User user) {
        if (credentialRepository == null || user == null || user.getId() == null) {
            return null;
        }
        AdminCredential credential = credentialRepository.findByUser_Id(user.getId()).orElse(null);
        if (credential != null && credential.isDeleted()) {
            throw inactiveAdmin();
        }
        return credential;
    }

    // Validate that the user remains an active Admin.
    private void validateAdminUser(User user) {
        if (user == null
                || user.getRole() != UserRole.ADMIN
                || user.getStatus() != UserStatus.ACTIVE) {
            throw inactiveAdmin();
        }
    }

    private ResponseStatusException inactiveAdmin() {
        return new ResponseStatusException(
                HttpStatus.UNAUTHORIZED,
                "Admin user is inactive or unauthorized"
        );
    }

    private ResponseStatusException invalidRefreshToken() {
        return new ResponseStatusException(
                HttpStatus.UNAUTHORIZED,
                "Invalid, expired or revoked refresh token"
        );
    }
}

