package com.dosth.backend.admin;

import java.time.Instant;
import java.util.List;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.AtomicLong;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;

public final class AdminTestSupport {

    private static final AtomicLong PHONE_COUNTER = new AtomicLong(
            10000000L + ThreadLocalRandom.current().nextInt(50000000)
    );

    private static final AtomicLong USERNAME_COUNTER = new AtomicLong(
            100000L + ThreadLocalRandom.current().nextInt(500000)
    );

    private static final AtomicLong CATEGORY_COUNTER = new AtomicLong(
            100000L + ThreadLocalRandom.current().nextInt(500000)
    );

    private AdminTestSupport() {
    }

    public static String nextPhoneNumber() {
        return "+9171" + String.format("%08d", PHONE_COUNTER.getAndIncrement());
    }

    public static String nextUsername() {
        return "admu" + USERNAME_COUNTER.getAndIncrement();
    }

    public static String nextCategoryName() {
        return "CatTest" + CATEGORY_COUNTER.getAndIncrement();
    }

    public static long createAdminUser(JdbcTemplate jdbc, String username, String status) {
        return createAdminUser(jdbc, username, status, false);
    }

    public static long createAdminUser(
            JdbcTemplate jdbc,
            String username,
            String status,
            boolean mustChangePassword
    ) {
        String phone = nextPhoneNumber();
        Long userId = jdbc.queryForObject(
                "INSERT INTO users (phone, role, status, created_at, updated_at) VALUES (?, CAST('ADMIN' AS user_role), CAST(? AS user_status), NOW(), NOW()) RETURNING id",
                Long.class, phone, status
        );

        jdbc.update(
                """
                INSERT INTO admin_credentials (
                    user_id, username, password_hash, totp_enabled, must_change_password, created_at, updated_at
                ) VALUES (?, ?, 'dummy_hash', false, ?, NOW(), NOW())
                """,
                userId, username, mustChangePassword
        );

        return userId;
    }

    public static long createCustomerUser(JdbcTemplate jdbc, String status) {
        String phone = nextPhoneNumber();
        return jdbc.queryForObject(
                "INSERT INTO users (phone, role, status, created_at, updated_at) VALUES (?, CAST('CUSTOMER' AS user_role), CAST(? AS user_status), NOW(), NOW()) RETURNING id",
                Long.class, phone, status
        );
    }

    public static long createHelperUser(JdbcTemplate jdbc, String approvalStatus) {
        String phone = nextPhoneNumber();
        Long helperId = jdbc.queryForObject(
                "INSERT INTO users (phone, role, status, created_at, updated_at) VALUES (?, CAST('HELPER' AS user_role), CAST('ACTIVE' AS user_status), NOW(), NOW()) RETURNING id",
                Long.class, phone
        );

        jdbc.update(
                "INSERT INTO helper_profiles (user_id, full_name, approval_status, created_at, updated_at) VALUES (?, 'Test Helper', CAST(? AS helper_approval_status), NOW(), NOW())",
                helperId, approvalStatus
        );

        return helperId;
    }

    public static String generateToken(JwtEncoder encoder, String issuer, String audience, Long userId, String role) {
        Instant now = Instant.now();
        Instant exp = now.plusSeconds(900);

        JwtClaimsSet claims = JwtClaimsSet.builder()
                .issuer(issuer)
                .subject(userId.toString())
                .audience(List.of(audience))
                .issuedAt(now)
                .expiresAt(exp)
                .claim("token_type", "access")
                .claim("roles", List.of(role))
                .build();

        JwsHeader header = JwsHeader.with(MacAlgorithm.HS256).build();
        return encoder.encode(JwtEncoderParameters.from(header, claims)).getTokenValue();
    }

    public static String generateAdminToken(
            JwtEncoder encoder,
            String issuer,
            String audience,
            Long userId,
            long tokenVersion
    ) {
        Instant now = Instant.now();
        Instant exp = now.plusSeconds(900);

        JwtClaimsSet claims = JwtClaimsSet.builder()
                .issuer(issuer)
                .subject(userId.toString())
                .audience(List.of(audience))
                .issuedAt(now)
                .expiresAt(exp)
                .claim("token_type", "access")
                .claim("roles", List.of("ADMIN"))
                .claim("tv", tokenVersion)
                .build();

        JwsHeader header = JwsHeader.with(MacAlgorithm.HS256).build();
        return encoder.encode(JwtEncoderParameters.from(header, claims)).getTokenValue();
    }
}
