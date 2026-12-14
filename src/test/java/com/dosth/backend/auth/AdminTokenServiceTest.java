package com.dosth.backend.auth;

import com.dosth.backend.dto.AdminTokenResponse;
import com.dosth.backend.entity.AdminCredential;
import com.dosth.backend.entity.RefreshToken;
import com.dosth.backend.repository.AdminCredentialRepository;
import com.dosth.backend.repository.RefreshTokenRepository;
import com.dosth.backend.service.AdminTokenService;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import org.mockito.Mock;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import org.mockito.MockitoAnnotations;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.server.ResponseStatusException;

import com.dosth.backend.entity.User;
import com.dosth.backend.entity.UserRole;
import com.dosth.backend.entity.UserStatus;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class AdminTokenServiceTest {

    @Mock
    private RefreshTokenRepository refreshTokenRepository;

    @Mock
    private AdminCredentialRepository credentialRepository;

    @Mock
    private JwtEncoder jwtEncoder;

    private AdminTokenService tokenService;

    private User adminUser;

    @BeforeEach
    void setUp() {
        MockitoAnnotations.openMocks(this);

        tokenService = new AdminTokenService(
                refreshTokenRepository,
                credentialRepository,
                jwtEncoder,
                "dosth-backend",
                "dosth-admin",
                900,
                604800
        );

        adminUser = createTestUser(1L, UserRole.ADMIN, UserStatus.ACTIVE);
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

    private Jwt createMockJwt(String tokenValue, Instant issuedAt, Instant expiresAt) {
        return Jwt.withTokenValue(tokenValue)
                .header("alg", "HS256")
                .claim("sub", "1")
                .claim("iss", "dosth-backend")
                .claim("aud", List.of("dosth-admin"))
                .claim("token_type", "access")
                .claim("roles", List.of("ADMIN"))
                .issuedAt(issuedAt)
                .expiresAt(expiresAt)
                .build();
    }

    @Test
    @DisplayName("1. Issue initial tokens produces valid access token and 7-day refresh token")
    void testIssueTokensSuccess() {
        Instant now = Instant.now();
        when(jwtEncoder.encode(any(JwtEncoderParameters.class)))
                .thenReturn(createMockJwt("mock.jwt.token", now, now.plusSeconds(900)));

        AdminTokenResponse response = tokenService.issueTokens(adminUser);

        assertThat(response).isNotNull();
        assertThat(response.accessToken()).isEqualTo("mock.jwt.token");
        assertThat(response.tokenType()).isEqualTo("Bearer");
        assertThat(response.expiresIn()).isEqualTo(900);
        assertThat(response.refreshToken()).isNotBlank();

        ArgumentCaptor<RefreshToken> captor = ArgumentCaptor.forClass(RefreshToken.class);
        verify(refreshTokenRepository).save(captor.capture());

        RefreshToken saved = captor.getValue();
        assertThat(saved.getUser()).isEqualTo(adminUser);
        assertThat(saved.getTokenHash()).isEqualTo(tokenService.hashToken(response.refreshToken()));
        assertThat(saved.getExpiresAt()).isAfter(OffsetDateTime.now().plusSeconds(604700));
        assertThat(saved.getRevokedAt()).isNull();
    }

    @Test
    @DisplayName("2. Rotate with valid refresh token succeeds, revokes old token atomically, and issues new tokens")
    void testRotateRefreshTokenSuccess() {
        String oldRawToken = "valid-raw-refresh-token-1234567890";
        String oldHash = tokenService.hashToken(oldRawToken);

        RefreshToken oldToken = new RefreshToken(
                adminUser,
                oldHash,
                OffsetDateTime.now().plusDays(5)
        );
        ReflectionTestUtils.setField(oldToken, "id", 10L);

        when(refreshTokenRepository.findByTokenHash(oldHash)).thenReturn(Optional.of(oldToken));
        when(refreshTokenRepository.revokeIfActive(eq(10L), any(OffsetDateTime.class), any(OffsetDateTime.class)))
                .thenReturn(1);

        Instant now = Instant.now();
        when(jwtEncoder.encode(any(JwtEncoderParameters.class)))
                .thenReturn(createMockJwt("new.jwt.token", now, now.plusSeconds(900)));

        AdminTokenResponse response = tokenService.rotateRefreshToken(oldRawToken);

        assertThat(response).isNotNull();
        assertThat(response.accessToken()).isEqualTo("new.jwt.token");
        assertThat(response.refreshToken()).isNotEqualTo(oldRawToken);

        verify(refreshTokenRepository).revokeIfActive(eq(10L), any(OffsetDateTime.class), any(OffsetDateTime.class));
        verify(refreshTokenRepository).save(any(RefreshToken.class));
    }

    @Test
    @DisplayName("3. Unknown refresh token is rejected with 401")
    void testRotateUnknownTokenRejected() {
        String unknownToken = "unknown-token-string";
        String hash = tokenService.hashToken(unknownToken);

        when(refreshTokenRepository.findByTokenHash(hash)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> tokenService.rotateRefreshToken(unknownToken))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("Invalid, expired or revoked refresh token");

        verify(refreshTokenRepository, never()).revokeIfActive(any(), any(), any());
    }

    @Test
    @DisplayName("4. Expired refresh token is rejected with 401")
    void testRotateExpiredTokenRejected() {
        String rawToken = "expired-token-string";
        String hash = tokenService.hashToken(rawToken);

        RefreshToken expiredToken = new RefreshToken(
                adminUser,
                hash,
                OffsetDateTime.now().minusHours(1)
        );
        ReflectionTestUtils.setField(expiredToken, "id", 11L);

        when(refreshTokenRepository.findByTokenHash(hash)).thenReturn(Optional.of(expiredToken));

        assertThatThrownBy(() -> tokenService.rotateRefreshToken(rawToken))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("Invalid, expired or revoked refresh token");

        verify(refreshTokenRepository, never()).revokeIfActive(any(), any(), any());
    }

    @Test
    @DisplayName("5. Revoked refresh token is rejected with 401")
    void testRotateAlreadyRevokedTokenRejected() {
        String rawToken = "revoked-token-string";
        String hash = tokenService.hashToken(rawToken);

        RefreshToken revokedToken = new RefreshToken(
                adminUser,
                hash,
                OffsetDateTime.now().plusDays(2)
        );
        ReflectionTestUtils.setField(revokedToken, "id", 12L);
        revokedToken.revoke();

        when(refreshTokenRepository.findByTokenHash(hash)).thenReturn(Optional.of(revokedToken));

        assertThatThrownBy(() -> tokenService.rotateRefreshToken(rawToken))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("Invalid, expired or revoked refresh token");

        verify(refreshTokenRepository, never()).revokeIfActive(any(), any(), any());
    }

    @Test
    @DisplayName("6. Refresh token belonging to inactive or suspended user is rejected with 401")
    void testRotateInactiveUserTokenRejected() {
        User suspendedUser = createTestUser(2L, UserRole.ADMIN, UserStatus.SUSPENDED);
        String rawToken = "suspended-user-token";
        String hash = tokenService.hashToken(rawToken);

        RefreshToken token = new RefreshToken(
                suspendedUser,
                hash,
                OffsetDateTime.now().plusDays(2)
        );
        ReflectionTestUtils.setField(token, "id", 13L);

        when(refreshTokenRepository.findByTokenHash(hash)).thenReturn(Optional.of(token));

        assertThatThrownBy(() -> tokenService.rotateRefreshToken(rawToken))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("Admin user is inactive or unauthorized");

        verify(refreshTokenRepository, never()).revokeIfActive(any(), any(), any());
    }

    @Test
    @DisplayName("7. Refresh token belonging to non-Admin user is rejected with 401")
    void testRotateNonAdminUserTokenRejected() {
        User customerUser = createTestUser(3L, UserRole.CUSTOMER, UserStatus.ACTIVE);
        String rawToken = "customer-user-token";
        String hash = tokenService.hashToken(rawToken);

        RefreshToken token = new RefreshToken(
                customerUser,
                hash,
                OffsetDateTime.now().plusDays(2)
        );
        ReflectionTestUtils.setField(token, "id", 14L);

        when(refreshTokenRepository.findByTokenHash(hash)).thenReturn(Optional.of(token));

        assertThatThrownBy(() -> tokenService.rotateRefreshToken(rawToken))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("Admin user is inactive or unauthorized");

        verify(refreshTokenRepository, never()).revokeIfActive(any(), any(), any());
    }

    @Test
    @DisplayName("8. Concurrent refresh race condition: if revokeIfActive returns 0, reject with 401")
    void testConcurrentRefreshRejected() {
        String rawToken = "concurrent-token";
        String hash = tokenService.hashToken(rawToken);

        RefreshToken token = new RefreshToken(
                adminUser,
                hash,
                OffsetDateTime.now().plusDays(2)
        );
        ReflectionTestUtils.setField(token, "id", 15L);

        when(refreshTokenRepository.findByTokenHash(hash)).thenReturn(Optional.of(token));
        // Another thread already updated the row
        when(refreshTokenRepository.revokeIfActive(eq(15L), any(OffsetDateTime.class), any(OffsetDateTime.class)))
                .thenReturn(0);

        assertThatThrownBy(() -> tokenService.rotateRefreshToken(rawToken))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("Invalid, expired or revoked refresh token");

        verify(refreshTokenRepository, never()).save(any());
    }

    @Test
    @DisplayName("9. Logout successfully revokes active refresh token")
    void testLogoutSuccess() {
        String rawToken = "logout-token";
        String hash = tokenService.hashToken(rawToken);

        RefreshToken token = new RefreshToken(
                adminUser,
                hash,
                OffsetDateTime.now().plusDays(2)
        );
        ReflectionTestUtils.setField(token, "id", 16L);

        when(refreshTokenRepository.findByTokenHash(hash)).thenReturn(Optional.of(token));
        when(refreshTokenRepository.revokeIfActive(eq(16L), any(OffsetDateTime.class), any(OffsetDateTime.class)))
                .thenReturn(1);

        tokenService.revokeRefreshToken(rawToken);

        verify(refreshTokenRepository).revokeIfActive(eq(16L), any(OffsetDateTime.class), any(OffsetDateTime.class));
    }

    @Test
    @DisplayName("10. Logout with already revoked token throws 401")
    void testLogoutAlreadyRevokedToken() {
        String rawToken = "already-revoked-token";
        String hash = tokenService.hashToken(rawToken);

        RefreshToken token = new RefreshToken(
                adminUser,
                hash,
                OffsetDateTime.now().plusDays(2)
        );
        ReflectionTestUtils.setField(token, "id", 17L);
        token.revoke();

        when(refreshTokenRepository.findByTokenHash(hash)).thenReturn(Optional.of(token));

        assertThatThrownBy(() -> tokenService.revokeRefreshToken(rawToken))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("Invalid, expired or revoked refresh token");
    }

    @Test
    @DisplayName("11. Access JWT includes required claims: sub, iss, aud, token_type, roles")
    void testAccessTokenClaims() {
        ArgumentCaptor<JwtEncoderParameters> captor = ArgumentCaptor.forClass(JwtEncoderParameters.class);
        Instant now = Instant.now();
        when(jwtEncoder.encode(captor.capture()))
                .thenReturn(createMockJwt("encoded.token", now, now.plusSeconds(900)));

        String token = tokenService.generateAccessToken(adminUser);

        assertThat(token).isEqualTo("encoded.token");
        JwtEncoderParameters params = captor.getValue();
        assertThat(params.getClaims().getClaimAsString("sub")).isEqualTo("1");
        assertThat(params.getClaims().getClaimAsString("iss")).isEqualTo("dosth-backend");
        assertThat(params.getClaims().getClaimAsStringList("aud")).contains("dosth-admin");
        assertThat(params.getClaims().getClaimAsString("token_type")).isEqualTo("access");
        assertThat(params.getClaims().getClaimAsStringList("roles")).contains("ADMIN");
        assertThat((Long) params.getClaims().getClaim("tv")).isEqualTo(0L);
    }

    @Test
    @DisplayName("12. Access token carries ADMIN role, current tv claim, and mustChangePassword")
    void testTokenClaimsWithVersionAndMustChangePassword() {
        AdminCredential cred = new AdminCredential(
                adminUser,
                "ops_admin",
                "hash",
                true,
                null
        );
        ReflectionTestUtils.setField(cred, "tokenVersion", 4L);
        when(credentialRepository.findByUser_Id(1L)).thenReturn(Optional.of(cred));

        ArgumentCaptor<JwtEncoderParameters> captor = ArgumentCaptor.forClass(JwtEncoderParameters.class);
        Instant now = Instant.now();
        when(jwtEncoder.encode(captor.capture()))
                .thenReturn(createMockJwt("admin.jwt", now, now.plusSeconds(900)));

        AdminTokenResponse response = tokenService.issueTokens(adminUser);

        assertThat(response.mustChangePassword()).isTrue();
        JwtEncoderParameters params = captor.getValue();
        assertThat(params.getClaims().getClaimAsStringList("roles")).containsExactly("ADMIN");
        assertThat((Long) params.getClaims().getClaim("tv")).isEqualTo(4L);
        assertThat((Boolean) params.getClaims().getClaim("pwd_change_required")).isTrue();
    }

    @Test
    @DisplayName("13. Soft-deleted admin credential is rejected on refresh rotation")
    void testRotateDeletedAdminRejected() {
        AdminCredential deletedCred = new AdminCredential(adminUser, "deleted_admin", "hash");
        ReflectionTestUtils.setField(deletedCred, "deletedAt", OffsetDateTime.now().minusMinutes(5));
        when(credentialRepository.findByUser_Id(1L)).thenReturn(Optional.of(deletedCred));

        String rawToken = "deleted-admin-refresh-token";
        String hash = tokenService.hashToken(rawToken);
        RefreshToken token = new RefreshToken(adminUser, hash, OffsetDateTime.now().plusDays(1));
        ReflectionTestUtils.setField(token, "id", 21L);
        when(refreshTokenRepository.findByTokenHash(hash)).thenReturn(Optional.of(token));

        assertThatThrownBy(() -> tokenService.rotateRefreshToken(rawToken))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("Admin user is inactive or unauthorized");

        verify(refreshTokenRepository, never()).revokeIfActive(any(), any(), any());
    }
}
