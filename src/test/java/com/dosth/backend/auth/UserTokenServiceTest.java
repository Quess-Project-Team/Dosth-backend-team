package com.dosth.backend.auth;

import com.dosth.backend.common.exception.ApiException;
import com.dosth.backend.dto.UserAuthResponse;
import com.dosth.backend.entity.RefreshToken;
import com.dosth.backend.entity.User;
import com.dosth.backend.entity.UserRole;
import com.dosth.backend.entity.UserStatus;
import com.dosth.backend.repository.RefreshTokenRepository;
import com.dosth.backend.repository.UserAuthRepository;
import com.dosth.backend.repository.UserAuthRepository.LoginAccount;
import com.dosth.backend.repository.UserRepository;
import com.dosth.backend.service.UserTokenService;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.MockitoAnnotations;
import org.springframework.http.HttpStatus;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.server.ResponseStatusException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class UserTokenServiceTest {

    @Mock
    private RefreshTokenRepository refreshTokenRepository;

    @Mock
    private UserRepository userRepository;

    @Mock
    private UserAuthRepository userAuthRepository;

    @Mock
    private JwtEncoder jwtEncoder;

    private UserTokenService userTokenService;

    private User customerUser;
    private LoginAccount customerAccount;

    @BeforeEach
    void setUp() {
        MockitoAnnotations.openMocks(this);

        userTokenService = new UserTokenService(
                refreshTokenRepository,
                userRepository,
                userAuthRepository,
                jwtEncoder,
                "dosth-backend",
                "dosth-app",
                900L,
                604800L
        );

        customerUser = createTestUser(101L, UserRole.CUSTOMER, UserStatus.ACTIVE);
        customerAccount = new LoginAccount(
                101L, "cust_user", "hash", "CUSTOMER", "ACTIVE", "+919876543210", "Alice Smith", "alice@example.com", null
        );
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

    private Jwt createMockJwt(String tokenValue) {
        Instant now = Instant.now();
        return Jwt.withTokenValue(tokenValue)
                .header("alg", "HS256")
                .claim("sub", "101")
                .claim("iss", "dosth-backend")
                .claim("aud", List.of("dosth-app"))
                .claim("token_type", "access")
                .claim("roles", List.of("CUSTOMER"))
                .issuedAt(now)
                .expiresAt(now.plusSeconds(900))
                .build();
    }

    private String sha256Hex(String input) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(input.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hash);
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    @Test
    @DisplayName("1. Issue tokens creates access token with aud=dosth-app, correct claims, and persists SHA-256 hash of refresh token")
    void testIssueTokensClaimsAndHash() {
        when(userAuthRepository.findAccountSummary(101L)).thenReturn(Optional.of(customerAccount));
        when(userRepository.findById(101L)).thenReturn(Optional.of(customerUser));
        when(jwtEncoder.encode(any(JwtEncoderParameters.class))).thenReturn(createMockJwt("mock.access.jwt"));

        UserAuthResponse response = userTokenService.issueTokens(101L);

        assertThat(response).isNotNull();
        assertThat(response.accessToken()).isEqualTo("mock.access.jwt");
        assertThat(response.refreshToken()).isNotBlank();
        assertThat(response.expiresIn()).isEqualTo(900L);

        // Verify claims encoded
        ArgumentCaptor<JwtEncoderParameters> captor = ArgumentCaptor.forClass(JwtEncoderParameters.class);
        verify(jwtEncoder).encode(captor.capture());
        JwtClaimsSet claims = captor.getValue().getClaims();

        assertThat(claims.getClaimAsString("iss")).isEqualTo("dosth-backend");
        assertThat(claims.getSubject()).isEqualTo("101");
        assertThat(claims.getAudience()).containsExactly("dosth-app");
        assertThat(claims.getClaimAsString("token_type")).isEqualTo("access");
        List<String> roles = claims.getClaim("roles");
        assertThat(roles).containsExactly("CUSTOMER");

        // Verify persisted refresh token is SHA-256 hash, not raw token
        ArgumentCaptor<RefreshToken> tokenCaptor = ArgumentCaptor.forClass(RefreshToken.class);
        verify(refreshTokenRepository).save(tokenCaptor.capture());
        RefreshToken savedToken = tokenCaptor.getValue();

        assertThat(savedToken.getUser()).isEqualTo(customerUser);
        assertThat(savedToken.getTokenHash()).isEqualTo(sha256Hex(response.refreshToken()));
        assertThat(savedToken.getTokenHash()).isNotEqualTo(response.refreshToken());
    }

    @Test
    @DisplayName("2. Rotation revokes old token atomically and issues new token pair")
    void testRotateRefreshTokenSuccess() {
        String rawRefreshToken = "valid-raw-refresh-token-xyz";
        String tokenHash = sha256Hex(rawRefreshToken);

        RefreshToken existing = new RefreshToken(customerUser, tokenHash, OffsetDateTime.now().plusDays(7));
        ReflectionTestUtils.setField(existing, "id", 501L);

        when(refreshTokenRepository.findByTokenHash(tokenHash)).thenReturn(Optional.of(existing));
        when(userAuthRepository.findAccountSummary(101L)).thenReturn(Optional.of(customerAccount));
        when(refreshTokenRepository.revokeIfActive(eq(501L), any(), any())).thenReturn(1);
        when(jwtEncoder.encode(any(JwtEncoderParameters.class))).thenReturn(createMockJwt("new.access.jwt"));

        UserAuthResponse response = userTokenService.rotateRefreshToken(rawRefreshToken);

        assertThat(response).isNotNull();
        assertThat(response.accessToken()).isEqualTo("new.access.jwt");
        assertThat(response.refreshToken()).isNotEqualTo(rawRefreshToken);

        verify(refreshTokenRepository).revokeIfActive(eq(501L), any(), any());
        verify(refreshTokenRepository).save(any(RefreshToken.class));
    }

    @Test
    @DisplayName("3. Rotation with expired or revoked token throws 401")
    void testRotateRevokedOrExpiredTokenThrows401() {
        String rawRefreshToken = "revoked-token";
        String tokenHash = sha256Hex(rawRefreshToken);

        // Already revoked
        RefreshToken existing = new RefreshToken(customerUser, tokenHash, OffsetDateTime.now().plusDays(7));
        ReflectionTestUtils.setField(existing, "id", 502L);
        ReflectionTestUtils.setField(existing, "revokedAt", OffsetDateTime.now().minusHours(1));

        when(refreshTokenRepository.findByTokenHash(tokenHash)).thenReturn(Optional.of(existing));

        assertThatThrownBy(() -> userTokenService.rotateRefreshToken(rawRefreshToken))
                .isInstanceOf(ResponseStatusException.class)
                .satisfies(ex -> assertThat(((ResponseStatusException) ex).getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED));

        verify(refreshTokenRepository, never()).revokeIfActive(any(), any(), any());
    }

    @Test
    @DisplayName("4. Rotation with ADMIN user's refresh token throws 401 and does NOT revoke the admin token")
    void testRotateAdminRefreshTokenThrows401AndDoesNotRevoke() {
        String rawRefreshToken = "admin-refresh-token";
        String tokenHash = sha256Hex(rawRefreshToken);

        User adminUser = createTestUser(1L, UserRole.ADMIN, UserStatus.ACTIVE);
        RefreshToken existing = new RefreshToken(adminUser, tokenHash, OffsetDateTime.now().plusDays(7));
        ReflectionTestUtils.setField(existing, "id", 503L);

        LoginAccount adminAccount = new LoginAccount(
                1L, "admin_user", "hash", "ADMIN", "ACTIVE", "+919876543210", "Admin", null, null
        );

        when(refreshTokenRepository.findByTokenHash(tokenHash)).thenReturn(Optional.of(existing));
        when(userAuthRepository.findAccountSummary(1L)).thenReturn(Optional.of(adminAccount));

        assertThatThrownBy(() -> userTokenService.rotateRefreshToken(rawRefreshToken))
                .isInstanceOf(ResponseStatusException.class)
                .satisfies(ex -> assertThat(((ResponseStatusException) ex).getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED));

        // Must NOT revoke the admin token
        verify(refreshTokenRepository, never()).revokeIfActive(any(), any(), any());
        verify(refreshTokenRepository, never()).save(any());
    }

    @Test
    @DisplayName("5. Inactive user status during rotation throws 401")
    void testRotateInactiveUserThrows401() {
        String rawRefreshToken = "some-token";
        String tokenHash = sha256Hex(rawRefreshToken);

        RefreshToken existing = new RefreshToken(customerUser, tokenHash, OffsetDateTime.now().plusDays(7));
        ReflectionTestUtils.setField(existing, "id", 504L);

        LoginAccount suspendedAccount = new LoginAccount(
                101L, "cust_user", "hash", "CUSTOMER", "SUSPENDED", "+919876543210", "Alice Smith", "alice@example.com", null
        );

        when(refreshTokenRepository.findByTokenHash(tokenHash)).thenReturn(Optional.of(existing));
        when(userAuthRepository.findAccountSummary(101L)).thenReturn(Optional.of(suspendedAccount));

        assertThatThrownBy(() -> userTokenService.rotateRefreshToken(rawRefreshToken))
                .isInstanceOf(ResponseStatusException.class)
                .satisfies(ex -> assertThat(((ResponseStatusException) ex).getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED));

        verify(refreshTokenRepository, never()).revokeIfActive(any(), any(), any());
    }

    @Test
    @DisplayName("6. Helper REJECTED refresh succeeds with approvalStatus=REJECTED; SUSPENDED throws 401")
    void testRotateBlockedHelperThrows401() {
        String rawRefreshToken = "helper-token";
        String tokenHash = sha256Hex(rawRefreshToken);

        User helperUser = createTestUser(201L, UserRole.HELPER, UserStatus.ACTIVE);
        RefreshToken existing = new RefreshToken(helperUser, tokenHash, OffsetDateTime.now().plusDays(7));
        ReflectionTestUtils.setField(existing, "id", 505L);

        LoginAccount rejectedHelper = new LoginAccount(
                201L, "helper_bob", "hash", "HELPER", "ACTIVE", "+919876543210", "Bob", null, "REJECTED"
        );

        when(refreshTokenRepository.findByTokenHash(tokenHash)).thenReturn(Optional.of(existing));
        when(userAuthRepository.findAccountSummary(201L)).thenReturn(Optional.of(rejectedHelper));
        when(refreshTokenRepository.revokeIfActive(eq(505L), any(), any())).thenReturn(1);
        when(jwtEncoder.encode(any(JwtEncoderParameters.class))).thenReturn(createMockJwt("rejected.helper.jwt"));

        UserAuthResponse rotated = userTokenService.rotateRefreshToken(rawRefreshToken);
        assertThat(rotated.user().approvalStatus()).isEqualTo("REJECTED");
        verify(refreshTokenRepository).revokeIfActive(eq(505L), any(), any());

        // SUSPENDED helper refresh must still be rejected without revocation
        LoginAccount suspendedHelper = new LoginAccount(
                201L, "helper_bob", "hash", "HELPER", "ACTIVE", "+919876543210", "Bob", null, "SUSPENDED"
        );
        when(userAuthRepository.findAccountSummary(201L)).thenReturn(Optional.of(suspendedHelper));

        assertThatThrownBy(() -> userTokenService.rotateRefreshToken(rawRefreshToken))
                .isInstanceOf(ResponseStatusException.class)
                .satisfies(ex -> assertThat(((ResponseStatusException) ex).getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED));

        verify(refreshTokenRepository, org.mockito.Mockito.times(1)).revokeIfActive(any(), any(), any());
    }

    @Test
    @DisplayName("7. Logout revokes token, and second logout with same token throws 401")
    void testLogoutRevokesAndSubsequentLogoutThrows401() {
        String rawRefreshToken = "logout-token";
        String tokenHash = sha256Hex(rawRefreshToken);

        RefreshToken existing = new RefreshToken(customerUser, tokenHash, OffsetDateTime.now().plusDays(7));
        ReflectionTestUtils.setField(existing, "id", 506L);

        when(refreshTokenRepository.findByTokenHash(tokenHash)).thenReturn(Optional.of(existing));
        when(userAuthRepository.findAccountSummary(101L)).thenReturn(Optional.of(customerAccount));
        when(refreshTokenRepository.revokeIfActive(eq(506L), any(), any())).thenReturn(1);

        // First logout succeeds
        userTokenService.revokeRefreshToken(rawRefreshToken);
        verify(refreshTokenRepository).revokeIfActive(eq(506L), any(), any());

        // Now mark existing token as revoked
        ReflectionTestUtils.setField(existing, "revokedAt", OffsetDateTime.now());

        // Second logout throws 401
        assertThatThrownBy(() -> userTokenService.revokeRefreshToken(rawRefreshToken))
                .isInstanceOf(ResponseStatusException.class)
                .satisfies(ex -> assertThat(((ResponseStatusException) ex).getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED));
    }
}
