package com.dosth.backend.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.options;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.test.web.servlet.MockMvc;

@SpringBootTest
@AutoConfigureMockMvc
class AdminOpsAndErrorEnvelopeHardeningIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private JwtEncoder jwtEncoder;

    @Autowired
    private ObjectMapper objectMapper;

    @Value("${jwt.issuer:dosth-backend}")
    private String issuer;

    @Value("${jwt.audience:dosth-admin}")
    private String adminAudience;

    @Value("${jwt.app-audience:dosth-app}")
    private String appAudience;

    private final List<Long> createdDisputeIds = new ArrayList<>();
    private final List<Long> createdBookingIds = new ArrayList<>();
    private final List<Long> createdCategoryIds = new ArrayList<>();
    private final List<Long> createdUserIds = new ArrayList<>();

    private Long activeAdminId;
    private String activeAdminToken;

    @BeforeEach
    void setUp() {
        String adminUsername = AdminTestSupport.nextUsername();
        activeAdminId = AdminTestSupport.createAdminUser(jdbcTemplate, adminUsername, "ACTIVE");
        createdUserIds.add(activeAdminId);
        activeAdminToken = AdminTestSupport.generateToken(jwtEncoder, issuer, adminAudience, activeAdminId, "ADMIN");
    }

    @AfterEach
    void tearDown() {
        for (Long id : createdDisputeIds) {
            jdbcTemplate.update("DELETE FROM audit_logs WHERE entity_type = 'disputes' AND entity_id = ?", id);
            jdbcTemplate.update("DELETE FROM disputes WHERE id = ?", id);
        }
        createdDisputeIds.clear();

        for (Long id : createdBookingIds) {
            jdbcTemplate.update("DELETE FROM bookings WHERE id = ?", id);
        }
        createdBookingIds.clear();

        for (Long id : createdCategoryIds) {
            jdbcTemplate.update("DELETE FROM audit_logs WHERE entity_type = 'categories' AND entity_id = ?", id);
            jdbcTemplate.update("DELETE FROM categories WHERE id = ?", id);
        }
        createdCategoryIds.clear();

        for (Long uid : createdUserIds) {
            jdbcTemplate.update("DELETE FROM refresh_tokens WHERE user_id = ?", uid);
            jdbcTemplate.update("DELETE FROM user_credentials WHERE user_id = ?", uid);
            jdbcTemplate.update("DELETE FROM helper_profiles WHERE user_id = ?", uid);
            jdbcTemplate.update("DELETE FROM customer_profiles WHERE user_id = ?", uid);
            jdbcTemplate.update("DELETE FROM admin_credentials WHERE user_id = ?", uid);
            jdbcTemplate.update("DELETE FROM users WHERE id = ?", uid);
        }
        createdUserIds.clear();
    }

    private String generateExpiredToken(Long userId, String role, String aud) {
        Instant past = Instant.now().minusSeconds(120);
        JwtClaimsSet claims = JwtClaimsSet.builder()
                .issuer(issuer)
                .audience(List.of(aud))
                .subject(String.valueOf(userId))
                .issuedAt(past.minusSeconds(600))
                .expiresAt(past)
                .claim("token_type", "access")
                .claim("roles", List.of(role))
                .build();
        return jwtEncoder.encode(JwtEncoderParameters.from(JwsHeader.with(MacAlgorithm.HS256).build(), claims)).getTokenValue();
    }

    @Test
    @DisplayName("2C-i. GET /api/v1/admin/categories validates active parameter strictly")
    void adminCategoriesValidatesActiveParam() throws Exception {
        mockMvc.perform(get("/api/v1/admin/categories?active=bogus")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + activeAdminToken))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_PARAMETER"));

        for (String valid : List.of("all", "true", "false")) {
            mockMvc.perform(get("/api/v1/admin/categories")
                            .param("active", valid)
                            .header(HttpHeaders.AUTHORIZATION, "Bearer " + activeAdminToken))
                    .andExpect(status().isOk());
        }
    }

    @Test
    @DisplayName("2C-ii. GET /api/v1/admin/bookings handles huge numeric search q safely without 500")
    void adminBookingsHandlesLargeNumericSearchSafely() throws Exception {
        String catName = AdminTestSupport.nextCategoryName();
        Long catId = jdbcTemplate.queryForObject(
                "INSERT INTO categories (name, description, active) VALUES (?, 'Desc', true) RETURNING id",
                Long.class, catName
        );
        createdCategoryIds.add(catId);

        Long custId = AdminTestSupport.createCustomerUser(jdbcTemplate, "ACTIVE");
        createdUserIds.add(custId);
        String bigNumericMarker = "9999999999999999999999";
        jdbcTemplate.update("INSERT INTO customer_profiles (user_id, full_name) VALUES (?, ?)", custId, "Large Search " + bigNumericMarker);

        Long bookingId = jdbcTemplate.queryForObject("""
                INSERT INTO bookings (
                    customer_id, category_id, booking_type, status,
                    address_text, service_location, estimated_hours, hourly_rate_snapshot,
                    minimum_hours_snapshot, commission_percent_snapshot, estimate_amount
                ) VALUES (
                    ?, ?, CAST('INSTANT' AS booking_type), CAST('COMPLETED' AS booking_status),
                    '123 Large St', ST_SetSRID(ST_MakePoint(77.5946, 12.9716), 4326),
                    1.0, 200.00, 1.0, 10.00, 200.00
                ) RETURNING id
                """, Long.class, custId, catId);
        createdBookingIds.add(bookingId);

        mockMvc.perform(get("/api/v1/admin/bookings")
                        .param("q", bigNumericMarker)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + activeAdminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content[0].id").value(bookingId));
    }

    @Test
    @DisplayName("2C-iii. GET /api/v1/admin/disputes validates sortBy whitelist and PATCH RESOLVED preserves bookings.status")
    void adminDisputesSortWhitelistAndNoBookingMutation() throws Exception {
        for (String validSort : List.of("createdAt", "updatedAt", "status")) {
            mockMvc.perform(get("/api/v1/admin/disputes")
                            .param("sortBy", validSort)
                            .header(HttpHeaders.AUTHORIZATION, "Bearer " + activeAdminToken))
                    .andExpect(status().isOk());
        }

        mockMvc.perform(get("/api/v1/admin/disputes")
                        .param("sortBy", "1;DROP TABLE users")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + activeAdminToken))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_PARAMETER"));

        String catName = AdminTestSupport.nextCategoryName();
        Long catId = jdbcTemplate.queryForObject(
                "INSERT INTO categories (name, description, active) VALUES (?, 'Desc', true) RETURNING id",
                Long.class, catName
        );
        createdCategoryIds.add(catId);

        Long custId = AdminTestSupport.createCustomerUser(jdbcTemplate, "ACTIVE");
        createdUserIds.add(custId);
        jdbcTemplate.update("INSERT INTO customer_profiles (user_id, full_name) VALUES (?, 'Dispute Cust')", custId);

        Long bookingId = jdbcTemplate.queryForObject("""
                INSERT INTO bookings (
                    customer_id, category_id, booking_type, status,
                    address_text, service_location, estimated_hours, hourly_rate_snapshot,
                    minimum_hours_snapshot, commission_percent_snapshot, estimate_amount
                ) VALUES (
                    ?, ?, CAST('INSTANT' AS booking_type), CAST('DISPUTED' AS booking_status),
                    '789 Dispute Rd', ST_SetSRID(ST_MakePoint(77.5946, 12.9716), 4326),
                    2.0, 300.00, 1.0, 10.00, 600.00
                ) RETURNING id
                """, Long.class, custId, catId);
        createdBookingIds.add(bookingId);

        Long disputeId = jdbcTemplate.queryForObject("""
                INSERT INTO disputes (booking_id, raised_by, status, reason)
                VALUES (?, ?, CAST('OPEN' AS dispute_status), 'Service quality concern for review')
                RETURNING id
                """, Long.class, bookingId, custId);
        createdDisputeIds.add(disputeId);

        mockMvc.perform(patch("/api/v1/admin/disputes/" + disputeId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + activeAdminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "status": "RESOLVED",
                                  "expectedStatus": "OPEN",
                                  "outcome": "Verified with customer and confirmed final resolution."
                                }
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("RESOLVED"));

        String bookingStatus = jdbcTemplate.queryForObject(
                "SELECT status::text FROM bookings WHERE id = ?", String.class, bookingId
        );
        assertThat(bookingStatus).isEqualTo("DISPUTED");
    }

    @Test
    @DisplayName("2C-iv. POST /api/v1/admin/auth/logout rejects customer refresh token without revoking it")
    void adminLogoutRejectsNonAdminRefreshTokenWithoutRevoking() throws Exception {
        String suffix = UUID.randomUUID().toString().replace("-", "").substring(0, 8);
        String username = "cust_" + suffix;
        String phone = AdminTestSupport.nextPhoneNumber();
        String password = "Test@Password123";

        String regJson = """
                {
                  "username": "%s",
                  "name": "Logout Test Cust",
                  "phone": "%s",
                  "email": "%s@example.com",
                  "password": "%s"
                }
                """.formatted(username, phone, username, password);

        String regBody = mockMvc.perform(post("/api/v1/auth/customer/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(regJson))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        Long custId = objectMapper.readTree(regBody).get("userId").asLong();
        createdUserIds.add(custId);

        String loginBody = mockMvc.perform(post("/api/v1/auth/customer/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"" + username + "\",\"password\":\"" + password + "\"}"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        String customerRefresh = objectMapper.readTree(loginBody).get("refreshToken").asText();

        mockMvc.perform(post("/api/v1/admin/auth/logout")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"refreshToken\":\"" + customerRefresh + "\"}"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("AUTHENTICATION_FAILED"));

        Map<String, Object> tokenRow = jdbcTemplate.queryForMap(
                "SELECT revoked_at FROM refresh_tokens WHERE user_id = ?", custId
        );
        assertThat(tokenRow.get("revoked_at")).isNull();
    }

    @Test
    @DisplayName("2D-i. Security 401/403 responses emit JSON ApiError across admin, customer, and helper routes")
    void securityUnauthorizedAndForbiddenEmitJsonApiError() throws Exception {
        Long custId = AdminTestSupport.createCustomerUser(jdbcTemplate, "ACTIVE");
        createdUserIds.add(custId);
        String custToken = AdminTestSupport.generateToken(jwtEncoder, issuer, appAudience, custId, "CUSTOMER");
        String expiredAdminToken = generateExpiredToken(activeAdminId, "ADMIN", adminAudience);

        // Missing token on admin, customer, helper
        for (String path : List.of("/api/v1/admin/categories", "/api/v1/customers/me", "/api/v1/helpers/me/profile")) {
            mockMvc.perform(get(path))
                    .andExpect(status().isUnauthorized())
                    .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                    .andExpect(jsonPath("$.code").value("AUTHENTICATION_FAILED"))
                    .andExpect(jsonPath("$.message").isNotEmpty())
                    .andExpect(jsonPath("$.timestamp").isNotEmpty())
                    .andExpect(jsonPath("$.path").value(path));
        }

        // Malformed bearer token on admin
        mockMvc.perform(get("/api/v1/admin/categories")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer not.a.jwt"))
                .andExpect(status().isUnauthorized())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andExpect(jsonPath("$.code").value("AUTHENTICATION_FAILED"));

        // Expired token on admin
        mockMvc.perform(get("/api/v1/admin/categories")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + expiredAdminToken))
                .andExpect(status().isUnauthorized())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andExpect(jsonPath("$.code").value("SESSION_EXPIRED"));

        // Wrong role (Customer calling Admin, Admin calling Helper)
        mockMvc.perform(get("/api/v1/admin/categories")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + custToken))
                .andExpect(status().isForbidden())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andExpect(jsonPath("$.code").value("FORBIDDEN"))
                .andExpect(jsonPath("$.path").value("/api/v1/admin/categories"));

        mockMvc.perform(get("/api/v1/helpers/me/profile")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + activeAdminToken))
                .andExpect(status().isForbidden())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andExpect(jsonPath("$.code").value("FORBIDDEN"))
                .andExpect(jsonPath("$.path").value("/api/v1/helpers/me/profile"));
    }

    @Test
    @DisplayName("2D-ii. Validation errors return fieldErrors on non-auth routes too")
    void validationErrorsReturnFieldErrorsOnNonAuthRoutes() throws Exception {
        Long custId = AdminTestSupport.createCustomerUser(jdbcTemplate, "ACTIVE");
        createdUserIds.add(custId);
        String custToken = AdminTestSupport.generateToken(jwtEncoder, issuer, appAudience, custId, "CUSTOMER");

        // Admin route
        mockMvc.perform(post("/api/v1/admin/categories")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + activeAdminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"))
                .andExpect(jsonPath("$.fieldErrors[0].field").value("name"))
                .andExpect(jsonPath("$.fieldErrors[0].message").isNotEmpty());

        // Customer payment route
        mockMvc.perform(post("/api/v1/payments/order")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + custToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"))
                .andExpect(jsonPath("$.fieldErrors[0].field").value("bookingId"))
                .andExpect(jsonPath("$.fieldErrors[0].message").isNotEmpty());
    }

    @Test
    @DisplayName("2D-iii. Unauthenticated CORS preflight succeeds for default non-prod origins and exposes Content-Disposition")
    void corsPreflightWorksWithoutTokenForDefaultDevOrigin() throws Exception {
        mockMvc.perform(options("/api/v1/admin/categories")
                        .header(HttpHeaders.ORIGIN, "http://localhost:5173")
                        .header(HttpHeaders.ACCESS_CONTROL_REQUEST_METHOD, "GET"))
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN, "http://localhost:5173"))
                .andExpect(header().string(HttpHeaders.ACCESS_CONTROL_EXPOSE_HEADERS, containsString("Content-Disposition")));
    }
}
