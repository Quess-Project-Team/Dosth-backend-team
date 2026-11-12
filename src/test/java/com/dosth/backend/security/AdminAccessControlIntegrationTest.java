package com.dosth.backend.security;

import java.time.Instant;
import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = {
    "jwt.secret=AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=",
    "admin.totp-encryption-key=AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA="
})
@AutoConfigureMockMvc
class AdminAccessControlIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JwtEncoder jwtEncoder;

    @Value("${jwt.issuer:dosth-backend}")
    private String defaultIssuer;

    @Value("${jwt.audience:dosth-admin}")
    private String defaultAudience;

    private String createToken(
            String issuer,
            String audience,
            String tokenType,
            List<String> roles,
            Instant issuedAt,
            Instant expiresAt
    ) {
        JwtClaimsSet.Builder builder = JwtClaimsSet.builder()
                .subject("10001")
                .issuedAt(issuedAt)
                .expiresAt(expiresAt);

        if (issuer != null) {
            builder.issuer(issuer);
        }
        if (audience != null) {
            builder.audience(List.of(audience));
        }
        if (tokenType != null) {
            builder.claim("token_type", tokenType);
        }
        if (roles != null) {
            builder.claim("roles", roles);
        }

        JwsHeader header = JwsHeader.with(MacAlgorithm.HS256).build();
        JwtEncoderParameters parameters = JwtEncoderParameters.from(header, builder.build());
        return jwtEncoder.encode(parameters).getTokenValue();
    }

    private String createValidAdminAccessToken() {
        Instant now = Instant.now();
        return createToken(
                defaultIssuer,
                defaultAudience,
                "access",
                List.of("ADMIN"),
                now,
                now.plusSeconds(900)
        );
    }

    @Test
    @DisplayName("1. Request without Authorization header returns 401 Unauthorized")
    void testMissingAuthorizationHeaderReturns401() throws Exception {
        mockMvc.perform(get("/api/v1/admin/customers"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    @DisplayName("2. Valid admin access token passes security filter (returns 404 for unknown endpoint)")
    void testValidAdminAccessTokenPassesSecurity() throws Exception {
        String token = createValidAdminAccessToken();

        MvcResult result = mockMvc.perform(get("/api/v1/admin/customers")
                        .header("Authorization", "Bearer " + token))
                .andReturn();

        int statusCode = result.getResponse().getStatus();

        assertThat(statusCode).isEqualTo(200);
    }

    @Test
    @DisplayName("3. Token with CUSTOMER role returns 403 Forbidden")
    void testCustomerRoleReturns403() throws Exception {
        Instant now = Instant.now();
        String token = createToken(
                defaultIssuer,
                defaultAudience,
                "access",
                List.of("CUSTOMER"),
                now,
                now.plusSeconds(900)
        );

        mockMvc.perform(get("/api/v1/admin/customers")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isForbidden());
    }

    @Test
    @DisplayName("Customer Management rejects a Helper role")
    void testHelperRoleReturns403() throws Exception {
        Instant now = Instant.now();
        String token = createToken(
                defaultIssuer,
                defaultAudience,
                "access",
                List.of("HELPER"),
                now,
                now.plusSeconds(900)
        );

        mockMvc.perform(get("/api/v1/admin/customers")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isForbidden());
    }

    @Test
    @DisplayName("4. Token with token_type 'refresh' returns 401 Unauthorized")
    void testRefreshTokenTypeReturns401() throws Exception {
        Instant now = Instant.now();
        String token = createToken(
                defaultIssuer,
                defaultAudience,
                "refresh",
                List.of("ADMIN"),
                now,
                now.plusSeconds(900)
        );

        mockMvc.perform(get("/api/v1/admin/test-protected")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isUnauthorized());
    }

    @Test
    @DisplayName("5. Token with wrong audience returns 401 Unauthorized")
    void testWrongAudienceReturns401() throws Exception {
        Instant now = Instant.now();
        String token = createToken(
                defaultIssuer,
                "wrong-audience",
                "access",
                List.of("ADMIN"),
                now,
                now.plusSeconds(900)
        );

        mockMvc.perform(get("/api/v1/admin/test-protected")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isUnauthorized());
    }

    @Test
    @DisplayName("6. Token with wrong issuer returns 401 Unauthorized")
    void testWrongIssuerReturns401() throws Exception {
        Instant now = Instant.now();
        String token = createToken(
                "wrong-issuer",
                defaultAudience,
                "access",
                List.of("ADMIN"),
                now,
                now.plusSeconds(900)
        );

        mockMvc.perform(get("/api/v1/admin/test-protected")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isUnauthorized());
    }

    @Test
    @DisplayName("7. Expired token returns 401 Unauthorized")
    void testExpiredTokenReturns401() throws Exception {
        Instant now = Instant.now();
        String token = createToken(
                defaultIssuer,
                defaultAudience,
                "access",
                List.of("ADMIN"),
                now.minusSeconds(1800),
                now.minusSeconds(900)
        );

        mockMvc.perform(get("/api/v1/admin/test-protected")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isUnauthorized());
    }

    @Test
    @DisplayName("8. Garbage bearer string returns 401 Unauthorized")
    void testGarbageBearerStringReturns401() throws Exception {
        mockMvc.perform(get("/api/v1/admin/test-protected")
                        .header("Authorization", "Bearer not-a-valid-jwt-token-string"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    @DisplayName("9. POST /api/v1/admin/auth/login with empty JSON returns 400 Bad Request without token")
    void testPublicLoginEndpointReachableWithoutTokenReturns400() throws Exception {
        mockMvc.perform(post("/api/v1/admin/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isBadRequest());
    }
}
