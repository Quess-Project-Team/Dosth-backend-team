package com.dosth.backend.auth;

import com.dosth.backend.admin.AdminTestSupport;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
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
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = {
    "jwt.secret=AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=",
    "admin.totp-encryption-key=AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA="
})
@AutoConfigureMockMvc
class CustomerHelperAuthApiIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private StringRedisTemplate redisTemplate;

    @Autowired
    private JwtEncoder jwtEncoder;

    @Autowired
    private ObjectMapper objectMapper;

    @Value("${jwt.issuer:dosth-backend}")
    private String issuer;

    @Value("${jwt.audience:dosth-admin}")
    private String adminAudience;

    private final Set<Long> createdUserIds = new HashSet<>();

    private static final AtomicLong SEQ = new AtomicLong(1);

    private String randomSuffix() {
        return Long.toString(SEQ.getAndIncrement()) + "_" + System.nanoTime() % 100000;
    }

    private String randomPhone() {
        return AdminTestSupport.nextPhoneNumber();
    }

    private void clearUserLoginRateLimitKeys() {
        for (String pattern : List.of("dosth:auth-rl:*", "user-login:*")) {
            Set<String> keys = redisTemplate.keys(pattern);
            if (keys != null && !keys.isEmpty()) {
                redisTemplate.delete(keys);
            }
        }
    }

    @BeforeEach
    void setUp() {
        clearUserLoginRateLimitKeys();
    }

    @AfterEach
    void tearDown() {
        clearUserLoginRateLimitKeys();

        if (!createdUserIds.isEmpty()) {
            for (Long userId : createdUserIds) {
                deleteUserData(userId);
            }
            createdUserIds.clear();
        }

        // Clean up any test users created by prefix
        List<Long> leftoverIds = jdbcTemplate.queryForList(
                "SELECT user_id FROM user_credentials WHERE username LIKE 't_%'",
                Long.class
        );
        for (Long id : leftoverIds) {
            deleteUserData(id);
        }

        List<Long> leftoverAdminIds = jdbcTemplate.queryForList(
                "SELECT user_id FROM admin_credentials WHERE username LIKE 't_%'",
                Long.class
        );
        for (Long id : leftoverAdminIds) {
            deleteUserData(id);
        }
    }

    private void deleteUserData(Long userId) {
        jdbcTemplate.update("DELETE FROM user_credentials WHERE user_id = ?", userId);
        jdbcTemplate.update("DELETE FROM admin_recovery_codes WHERE admin_credential_id IN (SELECT id FROM admin_credentials WHERE user_id = ?)", userId);
        jdbcTemplate.update("DELETE FROM admin_mfa_challenges WHERE admin_credential_id IN (SELECT id FROM admin_credentials WHERE user_id = ?)", userId);
        jdbcTemplate.update("DELETE FROM admin_credentials WHERE user_id = ?", userId);
        jdbcTemplate.update("DELETE FROM helper_categories WHERE helper_id = ?", userId);
        jdbcTemplate.update("DELETE FROM customer_profiles WHERE user_id = ?", userId);
        jdbcTemplate.update("DELETE FROM helper_profiles WHERE user_id = ?", userId);
        jdbcTemplate.update("DELETE FROM refresh_tokens WHERE user_id = ?", userId);
        jdbcTemplate.update("DELETE FROM users WHERE id = ?", userId);
    }

    private String sha256Hex(String input) {
        try {
            java.security.MessageDigest digest = java.security.MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(input.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            return java.util.HexFormat.of().formatHex(hash);
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    private String createAdminAccessToken(Long userId) {
        Instant now = Instant.now();
        JwtClaimsSet claims = JwtClaimsSet.builder()
                .issuer(issuer)
                .subject(userId.toString())
                .audience(List.of(adminAudience))
                .issuedAt(now)
                .expiresAt(now.plusSeconds(900))
                .claim("token_type", "access")
                .claim("roles", List.of("ADMIN"))
                .build();
        JwsHeader header = JwsHeader.with(MacAlgorithm.HS256).build();
        return jwtEncoder.encode(JwtEncoderParameters.from(header, claims)).getTokenValue();
    }

    @Test
    @DisplayName("1. Customer register 201: summary has role CUSTOMER, normalized values, no password, rows exist in DB, and password is encrypted")
    void testCustomerRegistrationSuccess() throws Exception {
        String suffix = randomSuffix();
        String username = "t_cust_" + suffix;
        String phone = randomPhone();
        String email = "t_cust_" + suffix + "@example.com";
        String password = "Secure#Pass123";

        String json = """
            {
                "username": "%s",
                "name": "  Test   Customer  ",
                "phone": "%s",
                "email": "%s",
                "password": "%s"
            }
            """.formatted(username.toUpperCase(), phone, email, password);

        MvcResult result = mockMvc.perform(post("/api/v1/auth/customer/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.role").value("CUSTOMER"))
                .andExpect(jsonPath("$.username").value(username.toLowerCase()))
                .andExpect(jsonPath("$.name").value("Test Customer"))
                .andExpect(jsonPath("$.phone").value(phone))
                .andExpect(jsonPath("$.email").value(email.toLowerCase()))
                .andExpect(jsonPath("$.password").doesNotExist())
                .andExpect(jsonPath("$.passwordHash").doesNotExist())
                .andReturn();

        JsonNode responseNode = objectMapper.readTree(result.getResponse().getContentAsString());
        Long userId = responseNode.get("userId").asLong();
        createdUserIds.add(userId);

        // Verify rows in DB
        Integer userCount = jdbcTemplate.queryForObject("SELECT count(*) FROM users WHERE id = ?", Integer.class, userId);
        assertThat(userCount).isEqualTo(1);

        String profileEmail = jdbcTemplate.queryForObject("SELECT email FROM customer_profiles WHERE user_id = ?", String.class, userId);
        assertThat(profileEmail).isEqualTo(email.toLowerCase());

        String storedHash = jdbcTemplate.queryForObject("SELECT password_hash FROM user_credentials WHERE user_id = ?", String.class, userId);
        assertThat(storedHash).isNotNull().startsWith("$2");
        assertThat(storedHash).isNotEqualTo(password);
    }

    @Test
    @DisplayName("2. Helper register 201 with PENDING_APPROVAL and Amendment A3: exactly 0 helper_categories, 1 helper_profiles, 1 user_credentials")
    void testHelperRegistrationSuccessAndA3ZeroCategories() throws Exception {
        String suffix = randomSuffix();
        String username = "t_help_" + suffix;
        String phone = randomPhone();
        String password = "Secure#Pass123";

        String json = """
            {
                "username": "%s",
                "name": "  Test   Helper  ",
                "phone": "%s",
                "password": "%s"
            }
            """.formatted(username, phone, password);

        MvcResult result = mockMvc.perform(post("/api/v1/auth/helper/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.role").value("HELPER"))
                .andExpect(jsonPath("$.username").value(username.toLowerCase()))
                .andExpect(jsonPath("$.name").value("Test Helper"))
                .andExpect(jsonPath("$.approvalStatus").value("PENDING_APPROVAL"))
                .andExpect(jsonPath("$.categories").doesNotExist())
                .andReturn();

        JsonNode responseNode = objectMapper.readTree(result.getResponse().getContentAsString());
        Long userId = responseNode.get("userId").asLong();
        createdUserIds.add(userId);

        // Amendment A3: exactly 0 rows in helper_categories, 1 in helper_profiles (PENDING_APPROVAL), 1 in user_credentials
        Integer categoryCount = jdbcTemplate.queryForObject(
                "SELECT count(*) FROM helper_categories WHERE helper_id = ?", Integer.class, userId);
        assertThat(categoryCount).isZero();

        Integer profileCount = jdbcTemplate.queryForObject(
                "SELECT count(*) FROM helper_profiles WHERE user_id = ? AND approval_status = CAST('PENDING_APPROVAL' AS helper_approval_status)", Integer.class, userId);
        assertThat(profileCount).isEqualTo(1);

        Integer credCount = jdbcTemplate.queryForObject(
                "SELECT count(*) FROM user_credentials WHERE user_id = ?", Integer.class, userId);
        assertThat(credCount).isEqualTo(1);
    }

    @Test
    @DisplayName("3. Duplicate username (case-insensitive) -> 409 USERNAME_TAKEN, duplicate phone -> 409 PHONE_ALREADY_REGISTERED")
    void testDuplicateUsernameAndPhoneRejection() throws Exception {
        String suffix = randomSuffix();
        String username = "t_user_" + suffix;
        String phone = randomPhone();

        // Register initial customer
        String json1 = """
            {
                "username": "%s",
                "name": "Initial User",
                "phone": "%s",
                "email": "user1_%s@example.com",
                "password": "Secure#Pass123"
            }
            """.formatted(username, phone, suffix);

        MvcResult result = mockMvc.perform(post("/api/v1/auth/customer/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json1))
                .andExpect(status().isCreated())
                .andReturn();
        Long userId = objectMapper.readTree(result.getResponse().getContentAsString()).get("userId").asLong();
        createdUserIds.add(userId);

        // Duplicate username (different case)
        String dupUsernameJson = """
            {
                "username": "%s",
                "name": "Duplicate User",
                "phone": "%s",
                "email": "diff_%s@example.com",
                "password": "Secure#Pass123"
            }
            """.formatted(username.toUpperCase(), randomPhone(), suffix);

        mockMvc.perform(post("/api/v1/auth/customer/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(dupUsernameJson))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("USERNAME_TAKEN"));

        // Duplicate phone
        String dupPhoneJson = """
            {
                "username": "t_other_%s",
                "name": "Duplicate Phone",
                "phone": "%s",
                "email": "other_%s@example.com",
                "password": "Secure#Pass123"
            }
            """.formatted(suffix, phone, suffix);

        mockMvc.perform(post("/api/v1/auth/customer/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(dupPhoneJson))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("PHONE_ALREADY_REGISTERED"));
    }

    @Test
    @DisplayName("4. Weak password and invalid fields return 400 VALIDATION_ERROR with fieldErrors without echoing secrets")
    void testValidationErrorAndNoSecretEcho() throws Exception {
        String weakPassword = "weak";
        String json = """
            {
                "username": "t_valid_user",
                "name": "Test User",
                "phone": "invalid-phone",
                "email": "bad-email",
                "password": "%s"
            }
            """.formatted(weakPassword);

        MvcResult result = mockMvc.perform(post("/api/v1/auth/customer/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"))
                .andExpect(jsonPath("$.fieldErrors").isArray())
                .andReturn();

        String responseBody = result.getResponse().getContentAsString();
        assertThat(responseBody).doesNotContain(weakPassword);
    }

    @Test
    @DisplayName("5. Duplicate email (same or different case) -> 409 EMAIL_ALREADY_REGISTERED; two accounts without email (helpers) allowed")
    void testDuplicateEmailRejectedAndHelpersWithoutEmailAllowed() throws Exception {
        String sharedEmail = "dup_email_" + randomSuffix() + "@example.com";

        String json1 = """
            {
                "username": "t_cust_a_%s",
                "name": "Member A",
                "phone": "%s",
                "email": "  %s  ",
                "password": "Secure#Pass123"
            }
            """.formatted(randomSuffix(), randomPhone(), sharedEmail);

        String jsonSameCase = """
            {
                "username": "t_cust_b_%s",
                "name": "Member B",
                "phone": "%s",
                "email": "%s",
                "password": "Secure#Pass123"
            }
            """.formatted(randomSuffix(), randomPhone(), sharedEmail);

        String jsonUpperCase = """
            {
                "username": "t_cust_c_%s",
                "name": "Member C",
                "phone": "%s",
                "email": "%s",
                "password": "Secure#Pass123"
            }
            """.formatted(randomSuffix(), randomPhone(), sharedEmail.toUpperCase(Locale.ROOT));

        MvcResult res1 = mockMvc.perform(post("/api/v1/auth/customer/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json1))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.email").value(sharedEmail.toLowerCase(Locale.ROOT)))
                .andReturn();
        createdUserIds.add(objectMapper.readTree(res1.getResponse().getContentAsString()).get("userId").asLong());

        mockMvc.perform(post("/api/v1/auth/customer/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(jsonSameCase))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("EMAIL_ALREADY_REGISTERED"))
                .andExpect(jsonPath("$.message").value("Email address is already registered"));

        mockMvc.perform(post("/api/v1/auth/customer/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(jsonUpperCase))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("EMAIL_ALREADY_REGISTERED"))
                .andExpect(jsonPath("$.message").value("Email address is already registered"));

        // Two helper accounts (which carry no email) remain allowed
        MvcResult h1 = mockMvc.perform(post("/api/v1/auth/helper/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                            {"username":"t_help_a_%s","name":"Helper A","phone":"%s","password":"Secure#Pass123"}
                            """.formatted(randomSuffix(), randomPhone())))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.email").doesNotExist())
                .andReturn();
        createdUserIds.add(objectMapper.readTree(h1.getResponse().getContentAsString()).get("userId").asLong());

        MvcResult h2 = mockMvc.perform(post("/api/v1/auth/helper/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                            {"username":"t_help_b_%s","name":"Helper B","phone":"%s","password":"Secure#Pass123"}
                            """.formatted(randomSuffix(), randomPhone())))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.email").doesNotExist())
                .andReturn();
        createdUserIds.add(objectMapper.readTree(h2.getResponse().getContentAsString()).get("userId").asLong());
    }

    @Test
    @DisplayName("6. Customer login success, GET /me returns same user, customer token on admin returns 403, no token returns 401")
    void testCustomerLoginAndMeAccess() throws Exception {
        String suffix = randomSuffix();
        String username = "t_cust_" + suffix;
        String phone = randomPhone();
        String password = "Secure#Pass123";

        String regJson = """
            {
                "username": "%s",
                "name": "Customer User",
                "phone": "%s",
                "email": "cust_%s@example.com",
                "password": "%s"
            }
            """.formatted(username, phone, suffix, password);

        MvcResult regRes = mockMvc.perform(post("/api/v1/auth/customer/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(regJson))
                .andExpect(status().isCreated())
                .andReturn();
        Long userId = objectMapper.readTree(regRes.getResponse().getContentAsString()).get("userId").asLong();
        createdUserIds.add(userId);

        // Login
        String loginJson = """
            {
                "username": "%s",
                "password": "%s"
            }
            """.formatted(username, password);

        MvcResult loginRes = mockMvc.perform(post("/api/v1/auth/customer/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(loginJson))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.accessToken").isString())
                .andExpect(jsonPath("$.refreshToken").isString())
                .andExpect(jsonPath("$.user.role").value("CUSTOMER"))
                .andReturn();

        String accessToken = objectMapper.readTree(loginRes.getResponse().getContentAsString()).get("accessToken").asText();

        // GET /me with token -> 200
        mockMvc.perform(get("/api/v1/auth/me")
                        .header("Authorization", "Bearer " + accessToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.userId").value(userId))
                .andExpect(jsonPath("$.username").value(username.toLowerCase()))
                .andExpect(jsonPath("$.role").value("CUSTOMER"));

        // GET /me without token -> 401
        mockMvc.perform(get("/api/v1/auth/me"))
                .andExpect(status().isUnauthorized());

        // Customer token on /api/v1/admin/customers -> 403
        mockMvc.perform(get("/api/v1/admin/customers")
                        .header("Authorization", "Bearer " + accessToken))
                .andExpect(status().isForbidden());
    }

    @Test
    @DisplayName("7. Helper login with PENDING_APPROVAL/REJECTED -> 200; approval SUSPENDED -> 403 HELPER_ACCOUNT_BLOCKED; users.status SUSPENDED -> 403 ACCOUNT_NOT_ACTIVE")
    void testHelperApprovalStatusTransitions() throws Exception {
        String suffix = randomSuffix();
        String username = "t_help_" + suffix;
        String phone = randomPhone();
        String password = "Secure#Pass123";

        String regJson = """
            {
                "username": "%s",
                "name": "Helper Person",
                "phone": "%s",
                "password": "%s"
            }
            """.formatted(username, phone, password);

        MvcResult regRes = mockMvc.perform(post("/api/v1/auth/helper/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(regJson))
                .andExpect(status().isCreated())
                .andReturn();
        Long userId = objectMapper.readTree(regRes.getResponse().getContentAsString()).get("userId").asLong();
        createdUserIds.add(userId);

        String loginJson = """
            {
                "username": "%s",
                "password": "%s"
            }
            """.formatted(username, password);

        // Login PENDING_APPROVAL -> 200
        mockMvc.perform(post("/api/v1/auth/helper/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(loginJson))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.user.approvalStatus").value("PENDING_APPROVAL"));

        // Direct DB update to REJECTED -> 200 with approvalStatus=REJECTED (KYC resubmission policy)
        jdbcTemplate.update("UPDATE helper_profiles SET approval_status = CAST('REJECTED' AS helper_approval_status) WHERE user_id = ?", userId);

        mockMvc.perform(post("/api/v1/auth/helper/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(loginJson))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.user.approvalStatus").value("REJECTED"));

        // Direct DB update to SUSPENDED -> 403 HELPER_ACCOUNT_BLOCKED
        jdbcTemplate.update("UPDATE helper_profiles SET approval_status = CAST('SUSPENDED' AS helper_approval_status) WHERE user_id = ?", userId);

        mockMvc.perform(post("/api/v1/auth/helper/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(loginJson))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("HELPER_ACCOUNT_BLOCKED"));

        // Reset approval and update users.status to SUSPENDED -> 403 ACCOUNT_NOT_ACTIVE
        jdbcTemplate.update("UPDATE helper_profiles SET approval_status = CAST('APPROVED' AS helper_approval_status) WHERE user_id = ?", userId);
        jdbcTemplate.update("UPDATE users SET status = CAST('SUSPENDED' AS user_status) WHERE id = ?", userId);

        mockMvc.perform(post("/api/v1/auth/helper/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(loginJson))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("ACCOUNT_NOT_ACTIVE"));
    }

    @Test
    @DisplayName("8. Cross-role login rejection and error uniformity between wrong password and unknown user")
    void testCrossRoleAndErrorUniformity() throws Exception {
        String suffix = randomSuffix();
        String custUsername = "t_cust_" + suffix;
        String helpUsername = "t_help_" + suffix;
        String password = "Secure#Pass123";

        // Register customer
        MvcResult r1 = mockMvc.perform(post("/api/v1/auth/customer/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                        {"username":"%s","name":"Cust","phone":"%s","email":"c%s@test.com","password":"%s"}
                        """.formatted(custUsername, randomPhone(), suffix, password)))
                .andExpect(status().isCreated())
                .andReturn();
        createdUserIds.add(objectMapper.readTree(r1.getResponse().getContentAsString()).get("userId").asLong());

        // Register helper
        MvcResult r2 = mockMvc.perform(post("/api/v1/auth/helper/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                        {"username":"%s","name":"Help","phone":"%s","password":"%s"}
                        """.formatted(helpUsername, randomPhone(), password)))
                .andExpect(status().isCreated())
                .andReturn();
        createdUserIds.add(objectMapper.readTree(r2.getResponse().getContentAsString()).get("userId").asLong());

        // Customer credentials on helper endpoint -> 401
        mockMvc.perform(post("/api/v1/auth/helper/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                        {"username":"%s","password":"%s"}
                        """.formatted(custUsername, password)))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("AUTHENTICATION_FAILED"))
                .andExpect(jsonPath("$.message").value("Invalid username or password"));

        // Helper credentials on customer endpoint -> 401
        mockMvc.perform(post("/api/v1/auth/customer/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                        {"username":"%s","password":"%s"}
                        """.formatted(helpUsername, password)))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("AUTHENTICATION_FAILED"))
                .andExpect(jsonPath("$.message").value("Invalid username or password"));

        // Wrong password -> 401
        MvcResult wrongPwResult = mockMvc.perform(post("/api/v1/auth/customer/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                        {"username":"%s","password":"WrongPassword123!"}
                        """.formatted(custUsername)))
                .andExpect(status().isUnauthorized())
                .andReturn();

        // Unknown username -> 401 with identical status and message
        MvcResult unknownUserResult = mockMvc.perform(post("/api/v1/auth/customer/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                        {"username":"t_unknown_999","password":"WrongPassword123!"}
                        """))
                .andExpect(status().isUnauthorized())
                .andReturn();

        JsonNode wrongPwJson = objectMapper.readTree(wrongPwResult.getResponse().getContentAsString());
        JsonNode unknownUserJson = objectMapper.readTree(unknownUserResult.getResponse().getContentAsString());

        assertThat(wrongPwJson.get("code").asText()).isEqualTo(unknownUserJson.get("code").asText());
        assertThat(wrongPwJson.get("message").asText()).isEqualTo(unknownUserJson.get("message").asText());
    }

    @Test
    @DisplayName("9. Refresh token rotation: new pair works, old refresh token returns 401; logout returns 204 then refresh returns 401")
    void testTokenRotationAndLogout() throws Exception {
        String suffix = randomSuffix();
        String username = "t_user_" + suffix;
        String password = "Secure#Pass123";

        MvcResult regRes = mockMvc.perform(post("/api/v1/auth/customer/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                        {"username":"%s","name":"Rotation Test","phone":"%s","email":"rot_%s@test.com","password":"%s"}
                        """.formatted(username, randomPhone(), suffix, password)))
                .andExpect(status().isCreated())
                .andReturn();
        createdUserIds.add(objectMapper.readTree(regRes.getResponse().getContentAsString()).get("userId").asLong());

        // Login to get tokens
        MvcResult loginRes = mockMvc.perform(post("/api/v1/auth/customer/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                        {"username":"%s","password":"%s"}
                        """.formatted(username, password)))
                .andExpect(status().isOk())
                .andReturn();

        String oldRefreshToken = objectMapper.readTree(loginRes.getResponse().getContentAsString()).get("refreshToken").asText();

        // Rotate refresh token -> 200
        MvcResult rotRes = mockMvc.perform(post("/api/v1/auth/refresh")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                        {"refreshToken":"%s"}
                        """.formatted(oldRefreshToken)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.accessToken").isString())
                .andExpect(jsonPath("$.refreshToken").isString())
                .andReturn();

        String newRefreshToken = objectMapper.readTree(rotRes.getResponse().getContentAsString()).get("refreshToken").asText();
        assertThat(newRefreshToken).isNotEqualTo(oldRefreshToken);

        // Old refresh token -> 401
        mockMvc.perform(post("/api/v1/auth/refresh")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                        {"refreshToken":"%s"}
                        """.formatted(oldRefreshToken)))
                .andExpect(status().isUnauthorized());

        // Logout with new refresh token -> 204
        mockMvc.perform(post("/api/v1/auth/logout")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                        {"refreshToken":"%s"}
                        """.formatted(newRefreshToken)))
                .andExpect(status().isNoContent());

        // Refresh with logged-out token -> 401
        mockMvc.perform(post("/api/v1/auth/refresh")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                        {"refreshToken":"%s"}
                        """.formatted(newRefreshToken)))
                .andExpect(status().isUnauthorized());
    }

    @Test
    @DisplayName("10. Admin access token (aud dosth-admin) on GET /api/v1/auth/me returns 403 (role mismatch)")
    void testAdminAccessTokenOnUserMeEndpointReturns403() throws Exception {
        Long adminUserId = 10001L;
        String adminToken = createAdminAccessToken(adminUserId);

        mockMvc.perform(get("/api/v1/auth/me")
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isForbidden());
    }

    @Test
    @DisplayName("11. Login rate limit: 5 attempts allowed, 6th returns 429 with Retry-After header")
    void testLoginRateLimitEnforced() throws Exception {
        String username = "t_rate_limit_" + randomSuffix();

        String loginJson = """
            {
                "username": "%s",
                "password": "WrongPassword123!"
            }
            """.formatted(username);

        for (int i = 1; i <= 5; i++) {
            mockMvc.perform(post("/api/v1/auth/customer/login")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(loginJson))
                    .andExpect(status().isUnauthorized());
        }

        // 6th attempt returns 429
        mockMvc.perform(post("/api/v1/auth/customer/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(loginJson))
                .andExpect(status().isTooManyRequests())
                .andExpect(header().exists(HttpHeaders.RETRY_AFTER))
                .andExpect(jsonPath("$.code").value("TOO_MANY_REQUESTS"));
    }

    @Test
    @DisplayName("12. Admin login endpoint smoke test returns 400 on empty body")
    void testAdminLoginSmoke() throws Exception {
        mockMvc.perform(post("/api/v1/admin/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isBadRequest());
    }

    @Test
    @DisplayName("13. ADMIN user refresh token sent to /api/v1/auth/refresh returns 401 and token is not revoked")
    void testAdminRefreshTokenRejectedOnUserRefreshEndpoint() throws Exception {
        String phone = randomPhone();
        Long adminUserId = jdbcTemplate.queryForObject(
                "INSERT INTO users (phone, role, status, created_at, updated_at) VALUES (?, CAST('ADMIN' AS user_role), CAST('ACTIVE' AS user_status), NOW(), NOW()) RETURNING id",
                Long.class, phone
        );
        createdUserIds.add(adminUserId);

        String rawToken = "t_admin_refresh_" + randomSuffix();
        String tokenHash = sha256Hex(rawToken);

        jdbcTemplate.update("""
                INSERT INTO refresh_tokens (user_id, token_hash, expires_at)
                VALUES (?, ?, NOW() + INTERVAL '7 days')
                """, adminUserId, tokenHash);

        mockMvc.perform(post("/api/v1/auth/refresh")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                        {"refreshToken":"%s"}
                        """.formatted(rawToken)))
                .andExpect(status().isUnauthorized());

        // Token must still be active (not revoked)
        Integer activeCount = jdbcTemplate.queryForObject(
                "SELECT count(*) FROM refresh_tokens WHERE token_hash = ? AND revoked_at IS NULL",
                Integer.class, tokenHash
        );
        assertThat(activeCount).isEqualTo(1);
    }
}
