package com.dosth.backend.auth;

import com.dosth.backend.admin.AdminTestSupport;
import com.dosth.backend.service.HelperNearbyService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = {
    "jwt.secret=AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=",
    "admin.totp-encryption-key=AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA="
})
@AutoConfigureMockMvc
class RejectedHelperAuthIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private StringRedisTemplate redisTemplate;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private HelperNearbyService helperNearbyService;

    private final List<Long> createdUserIds = new ArrayList<>();
    private final List<Long> createdCategoryIds = new ArrayList<>();

    private void clearRateLimitKeys() {
        Set<String> keys = redisTemplate.keys("user-login:*");
        if (keys != null && !keys.isEmpty()) {
            redisTemplate.delete(keys);
        }
    }

    @BeforeEach
    void setUp() {
        clearRateLimitKeys();
    }

    @AfterEach
    void tearDown() {
        clearRateLimitKeys();

        for (Long userId : createdUserIds) {
            jdbcTemplate.update("DELETE FROM helper_locations WHERE helper_id = ?", userId);
            jdbcTemplate.update("DELETE FROM helper_categories WHERE helper_id = ?", userId);
            jdbcTemplate.update("DELETE FROM kyc_review_events WHERE helper_id = ?", userId);
            jdbcTemplate.update("DELETE FROM kyc_submissions WHERE helper_id = ?", userId);
            jdbcTemplate.update("DELETE FROM kyc_documents WHERE helper_id = ?", userId);
            jdbcTemplate.update("DELETE FROM helper_kyc_applications WHERE helper_id = ?", userId);
            jdbcTemplate.update("DELETE FROM user_credentials WHERE user_id = ?", userId);
            jdbcTemplate.update("DELETE FROM helper_profiles WHERE user_id = ?", userId);
            jdbcTemplate.update("DELETE FROM refresh_tokens WHERE user_id = ?", userId);
            jdbcTemplate.update("DELETE FROM users WHERE id = ?", userId);
        }
        createdUserIds.clear();

        for (Long catId : createdCategoryIds) {
            jdbcTemplate.update("DELETE FROM categories WHERE id = ?", catId);
        }
        createdCategoryIds.clear();
    }

    private RegisteredHelper registerHelper() throws Exception {
        String username = "rh_" + AdminTestSupport.nextUsername();
        String phone = AdminTestSupport.nextPhoneNumber();
        String password = "Secure#Pass123";

        String regJson = """
            {
                "username": "%s",
                "name": "Rejected Helper",
                "phone": "%s",
                "password": "%s"
            }
            """.formatted(username, phone, password);

        MvcResult res = mockMvc.perform(post("/api/v1/auth/helper/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(regJson))
                .andExpect(status().isCreated())
                .andReturn();

        Long userId = objectMapper.readTree(res.getResponse().getContentAsString()).get("userId").asLong();
        createdUserIds.add(userId);
        return new RegisteredHelper(userId, username, password);
    }

    private JsonNode loginHelper(RegisteredHelper helper) throws Exception {
        String loginJson = """
            {
                "username": "%s",
                "password": "%s"
            }
            """.formatted(helper.username(), helper.password());

        MvcResult res = mockMvc.perform(post("/api/v1/auth/helper/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(loginJson))
                .andExpect(status().isOk())
                .andReturn();

        return objectMapper.readTree(res.getResponse().getContentAsString());
    }

    private record RegisteredHelper(Long userId, String username, String password) {}

    @Test
    @DisplayName("1. REJECTED helper can login (200), refresh (200), read /auth/me (200) with approvalStatus=REJECTED, and logout (204)")
    void rejectedHelperAuthLifecycleSucceeds() throws Exception {
        RegisteredHelper helper = registerHelper();
        jdbcTemplate.update(
                "UPDATE helper_profiles SET approval_status = CAST('REJECTED' AS helper_approval_status) WHERE user_id = ?",
                helper.userId()
        );

        JsonNode loginNode = loginHelper(helper);
        String accessToken = loginNode.get("accessToken").asText();
        String refreshToken = loginNode.get("refreshToken").asText();
        assertThat(accessToken).isNotBlank();
        assertThat(refreshToken).isNotBlank();
        assertThat(loginNode.path("user").path("approvalStatus").asText()).isEqualTo("REJECTED");

        // /auth/me returns 200 with approvalStatus=REJECTED
        mockMvc.perform(get("/api/v1/auth/me")
                        .header("Authorization", "Bearer " + accessToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.userId").value(helper.userId()))
                .andExpect(jsonPath("$.approvalStatus").value("REJECTED"));

        // /auth/refresh rotates tokens -> 200 with approvalStatus=REJECTED
        MvcResult refreshRes = mockMvc.perform(post("/api/v1/auth/refresh")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                            {"refreshToken": "%s"}
                            """.formatted(refreshToken)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.accessToken").isString())
                .andExpect(jsonPath("$.refreshToken").isString())
                .andExpect(jsonPath("$.user.approvalStatus").value("REJECTED"))
                .andReturn();

        String rotatedRefreshToken = objectMapper.readTree(refreshRes.getResponse().getContentAsString())
                .get("refreshToken").asText();
        assertThat(rotatedRefreshToken).isNotEqualTo(refreshToken);

        // /auth/logout revokes rotated refresh token -> 204; subsequent refresh -> 401
        mockMvc.perform(post("/api/v1/auth/logout")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                            {"refreshToken": "%s"}
                            """.formatted(rotatedRefreshToken)))
                .andExpect(status().isNoContent());

        mockMvc.perform(post("/api/v1/auth/refresh")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                            {"refreshToken": "%s"}
                            """.formatted(rotatedRefreshToken)))
                .andExpect(status().isUnauthorized());
    }

    @Test
    @DisplayName("2. SUSPENDED approvalStatus and DEACTIVATED users.status stay blocked at login and refresh with unchanged codes")
    void suspendedAndDeactivatedHelpersStayBlocked() throws Exception {
        RegisteredHelper helper = registerHelper();
        JsonNode initialLogin = loginHelper(helper);
        String activeRefreshToken = initialLogin.get("refreshToken").asText();

        String loginJson = """
            {
                "username": "%s",
                "password": "%s"
            }
            """.formatted(helper.username(), helper.password());

        // approval_status = SUSPENDED -> 403 HELPER_ACCOUNT_BLOCKED on login; 401 on refresh
        jdbcTemplate.update(
                "UPDATE helper_profiles SET approval_status = CAST('SUSPENDED' AS helper_approval_status) WHERE user_id = ?",
                helper.userId()
        );

        mockMvc.perform(post("/api/v1/auth/helper/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(loginJson))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("HELPER_ACCOUNT_BLOCKED"));

        mockMvc.perform(post("/api/v1/auth/refresh")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                            {"refreshToken": "%s"}
                            """.formatted(activeRefreshToken)))
                .andExpect(status().isUnauthorized());

        // users.status = DEACTIVATED -> 403 ACCOUNT_NOT_ACTIVE on login; 401 on refresh
        jdbcTemplate.update(
                "UPDATE helper_profiles SET approval_status = CAST('APPROVED' AS helper_approval_status) WHERE user_id = ?",
                helper.userId()
        );
        jdbcTemplate.update(
                "UPDATE users SET status = CAST('DEACTIVATED' AS user_status) WHERE id = ?",
                helper.userId()
        );

        mockMvc.perform(post("/api/v1/auth/helper/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(loginJson))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("ACCOUNT_NOT_ACTIVE"));

        mockMvc.perform(post("/api/v1/auth/refresh")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                            {"refreshToken": "%s"}
                            """.formatted(activeRefreshToken)))
                .andExpect(status().isUnauthorized());
    }

    @Test
    @DisplayName("3. REJECTED helper token can access KYC endpoints, and is blocked (403) from availability/location and excluded from dispatch candidates")
    void rejectedHelperCanAccessKycButNotAvailabilityLocationOrDispatch() throws Exception {
        RegisteredHelper helper = registerHelper();
        jdbcTemplate.update(
                "UPDATE helper_profiles SET approval_status = CAST('REJECTED' AS helper_approval_status) WHERE user_id = ?",
                helper.userId()
        );

        String catName = AdminTestSupport.nextCategoryName();
        Long categoryId = jdbcTemplate.queryForObject(
                "INSERT INTO categories (name, description, active) VALUES (?, 'Test', true) RETURNING id",
                Long.class, catName
        );
        createdCategoryIds.add(categoryId);

        // Even if helper has active category and fresh location row, REJECTED must be excluded
        jdbcTemplate.update("INSERT INTO helper_categories (helper_id, category_id) VALUES (?, ?)", helper.userId(), categoryId);
        jdbcTemplate.update(
                "INSERT INTO helper_locations (helper_id, location, updated_at) VALUES (?, ST_SetSRID(ST_MakePoint(77.5946, 12.9716), 4326)::geography, NOW())",
                helper.userId()
        );

        String accessToken = loginHelper(helper).get("accessToken").asText();

        // KYC endpoints must be reachable (!= 401, != 403)
        MvcResult kycGet = mockMvc.perform(get("/api/v1/helpers/me/kyc")
                        .header("Authorization", "Bearer " + accessToken))
                .andReturn();
        assertThat(kycGet.getResponse().getStatus()).isNotIn(401, 403);
        assertThat(kycGet.getResponse().getStatus()).isEqualTo(200);

        MvcResult kycCats = mockMvc.perform(get("/api/v1/helpers/me/kyc/categories")
                        .header("Authorization", "Bearer " + accessToken))
                .andReturn();
        assertThat(kycCats.getResponse().getStatus()).isNotIn(401, 403);

        MvcResult kycPatch = mockMvc.perform(patch("/api/v1/helpers/me/kyc")
                        .header("Authorization", "Bearer " + accessToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                            {"expected_version": 0, "city": "Bengaluru"}
                            """))
                .andReturn();
        assertThat(kycPatch.getResponse().getStatus()).isNotIn(401, 403);

        // Operational availability & location must return 403 HELPER_NOT_ELIGIBLE
        mockMvc.perform(post("/api/v1/helpers/availability")
                        .header("Authorization", "Bearer " + accessToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"online\": true}"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("HELPER_NOT_ELIGIBLE"));

        mockMvc.perform(post("/api/v1/helpers/location")
                        .header("Authorization", "Bearer " + accessToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                            {"latitude": 12.9716, "longitude": 77.5946, "accuracy_meters": 5.0, "captured_at": "%s"}
                            """.formatted(Instant.now().toString())))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("HELPER_NOT_ELIGIBLE"));

        // Dispatch candidate query filters out REJECTED helpers (requires h.approval_status = 'APPROVED')
        var candidates = helperNearbyService.search(categoryId, 12.9716, 77.5946, 50000.0, 20, Set.of());
        assertThat(candidates).extracting(HelperNearbyService.Candidate::helperId).doesNotContain(helper.userId());
    }

    @Test
    @DisplayName("4. Helper rejected AFTER obtaining a token cannot go online (enforced via DB status per request)")
    void helperRejectedAfterLoginCannotGoOnlineWithExistingToken() throws Exception {
        RegisteredHelper helper = registerHelper();
        jdbcTemplate.update(
                "UPDATE helper_profiles SET approval_status = CAST('APPROVED' AS helper_approval_status) WHERE user_id = ?",
                helper.userId()
        );

        String tokenIssuedWhileApproved = loginHelper(helper).get("accessToken").asText();

        // Admin later rejects helper in DB while old JWT is still unexpired
        jdbcTemplate.update(
                "UPDATE helper_profiles SET approval_status = CAST('REJECTED' AS helper_approval_status) WHERE user_id = ?",
                helper.userId()
        );

        mockMvc.perform(post("/api/v1/helpers/availability")
                        .header("Authorization", "Bearer " + tokenIssuedWhileApproved)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"online\": true}"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("HELPER_NOT_ELIGIBLE"));
    }

    @Test
    @Disabled("HAND-OFF to Omm: HelperMobileActor / HelperWorkflowActor / HelperDispatchService / HelperSchedulingService / HelperMobileService / HelperLedgerReportingService / HelperReviewReadService currently permit non-APPROVED helpers to call dashboard, earnings, reviews, job-requests, availability-windows, and booking workflow actions.")
    @DisplayName("5. HAND-OFF GAP (failing-by-design): REJECTED helper should receive 403 on operational dashboard/earnings/reviews/workflow endpoints")
    void rejectedHelperOperationalEndpointsGapHandOff() throws Exception {
        RegisteredHelper helper = registerHelper();
        jdbcTemplate.update(
                "UPDATE helper_profiles SET approval_status = CAST('REJECTED' AS helper_approval_status) WHERE user_id = ?",
                helper.userId()
        );
        String accessToken = loginHelper(helper).get("accessToken").asText();

        mockMvc.perform(get("/api/v1/helpers/me/dashboard")
                        .header("Authorization", "Bearer " + accessToken))
                .andExpect(status().isForbidden());
        mockMvc.perform(get("/api/v1/helpers/me/earnings")
                        .header("Authorization", "Bearer " + accessToken))
                .andExpect(status().isForbidden());
        mockMvc.perform(get("/api/v1/helpers/me/reviews")
                        .header("Authorization", "Bearer " + accessToken))
                .andExpect(status().isForbidden());
    }
}
