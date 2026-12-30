package com.dosth.backend.helpermobile;

import com.dosth.backend.entity.KycDocumentType;
import com.dosth.backend.storage.LocalKycDocumentStorage;
import com.dosth.backend.validation.KycUploadValidator;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.nio.file.Path;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.LongStream;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.not;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Integration tests for self-service helper category viewing and editing under default
 * helper.workflows.enabled=false (no class-level @Transactional so commits and locks execute cleanly).
 */
@SpringBootTest
@AutoConfigureMockMvc
@EnabledIfEnvironmentVariable(
        named = "DOSTH_HELPER_MOBILE_TEST_URL",
        matches = "jdbc:postgresql://127\\.0\\.0\\.1:[0-9]+/dosth_helper_mobile_test_[a-z0-9_]+"
)
class HelperMobileCategoriesIntegrationTest {

    private static final String PREFIX = "dosth:helper-mobile:test:" + UUID.randomUUID() + ":";

    @DynamicPropertySource
    static void isolatedResources(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> System.getenv("DOSTH_HELPER_MOBILE_TEST_URL"));
        registry.add("spring.data.redis.database", () -> 15);
        registry.add("helper.mobile.redis-key-prefix", () -> PREFIX);
        registry.add("kyc.storage.root", () -> Path.of("target", "helper-category-tests", UUID.randomUUID().toString()).toAbsolutePath().toString());
    }

    @Autowired private MockMvc mvc;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private JwtEncoder encoder;
    @Autowired private ObjectMapper objectMapper;
    @Autowired private LocalKycDocumentStorage storage;

    @Value("${jwt.issuer}") private String issuer;
    @Value("${jwt.app-audience}") private String appAudience;
    @Value("${jwt.audience:dosth-admin}") private String adminAudience;

    private final List<Long> userIds = new ArrayList<>();
    private final List<Long> categoryIds = new ArrayList<>();
    private final List<String> files = new ArrayList<>();

    @BeforeEach
    void isolationGuard() {
        assertThat(jdbc.queryForObject("SELECT current_database()", String.class))
                .startsWith("dosth_helper_mobile_test_");
    }

    @AfterEach
    void tearDown() {
        for (Long uid : userIds) {
            jdbc.update("DELETE FROM audit_logs WHERE actor_user_id = ? OR (entity_type = 'HELPER' AND entity_id = ?)", uid, uid);
            jdbc.update("DELETE FROM kyc_documents WHERE helper_id = ?", uid);
            jdbc.update("DELETE FROM helper_kyc_applications WHERE helper_id = ?", uid);
            jdbc.update("DELETE FROM helper_categories WHERE helper_id = ?", uid);
            jdbc.update("DELETE FROM helper_profiles WHERE user_id = ?", uid);
            jdbc.update("DELETE FROM users WHERE id = ?", uid);
        }
        userIds.clear();

        for (Long cid : categoryIds) {
            jdbc.update("DELETE FROM categories WHERE id = ?", cid);
        }
        categoryIds.clear();

        for (String key : files) {
            storage.delete(key);
        }
        files.clear();
    }

    @Test
    void getCategoriesReturnsOrderedActiveAvailableAndSelectedIncludingInactive() throws Exception {
        long helperId = createApprovedHelper();
        long catOrder2 = createCategory("Cat-B-" + UUID.randomUUID(), true, 200);
        long catOrder1 = createCategory("Cat-A-" + UUID.randomUUID(), true, 100);
        long catInactive = createCategory("Cat-Inactive-" + UUID.randomUUID(), false, 10);

        jdbc.update("INSERT INTO helper_categories(helper_id, category_id) VALUES (?, ?)", helperId, catOrder2);
        jdbc.update("INSERT INTO helper_categories(helper_id, category_id) VALUES (?, ?)", helperId, catInactive);

        MvcResult result = mvc.perform(get("/api/v1/helpers/me/categories")
                        .header("Authorization", "Bearer " + token(helperId, "HELPER", appAudience)))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.available[*].id", not(hasItem((int) catInactive))))
                .andExpect(jsonPath("$.selected[?(@.id == " + catOrder2 + ")].active", contains(true)))
                .andExpect(jsonPath("$.selected[?(@.id == " + catInactive + ")].active", contains(false)))
                .andReturn();

        JsonNode root = objectMapper.readTree(result.getResponse().getContentAsString());
        List<Long> availableIds = new ArrayList<>();
        for (JsonNode n : root.path("available")) {
            assertThat(n.path("active").asBoolean()).isTrue();
            availableIds.add(n.path("id").asLong());
        }
        assertThat(availableIds).contains(catOrder1, catOrder2);
        assertThat(availableIds.indexOf(catOrder1)).isLessThan(availableIds.indexOf(catOrder2));
    }

    @Test
    void putAddRemoveReplaceUpdatesProfileAndDashboardPreservesAddedAtAndAudits() throws Exception {
        long helperId = createApprovedHelper();
        long catA = createCategory("CatA-" + UUID.randomUUID(), true, 10);
        long catB = createCategory("CatB-" + UUID.randomUUID(), true, 20);
        long catC = createCategory("CatC-" + UUID.randomUUID(), true, 30);

        OffsetDateTime pastAddedAt = OffsetDateTime.parse("2025-01-15T10:00:00Z");
        jdbc.update("INSERT INTO helper_categories(helper_id, category_id, added_at) VALUES (?, ?, ?)",
                helperId, catA, pastAddedAt);

        String bearer = "Bearer " + token(helperId, "HELPER", appAudience);

        // 1. Add catB alongside catA -> catA added_at preserved
        mvc.perform(put("/api/v1/helpers/me/categories")
                        .header("Authorization", bearer)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"category_ids\":[" + catA + "," + catB + "]}"))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.categories[*].id", contains((int) catA, (int) catB)));

        OffsetDateTime catAStampAfterAdd = jdbc.queryForObject(
                "SELECT added_at FROM helper_categories WHERE helper_id = ? AND category_id = ?",
                OffsetDateTime.class, helperId, catA
        );
        assertThat(catAStampAfterAdd).isEqualTo(pastAddedAt);

        // Dashboard reflects updated categories
        mvc.perform(get("/api/v1/helpers/me/dashboard").header("Authorization", bearer))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.profile.categories[*].id", contains((int) catA, (int) catB)));

        // Set identifiable past timestamp on catB, then replace catA with catC (simultaneous add + remove)
        OffsetDateTime catBPast = OffsetDateTime.parse("2025-02-01T12:00:00Z");
        jdbc.update("UPDATE helper_categories SET added_at = ? WHERE helper_id = ? AND category_id = ?",
                catBPast, helperId, catB);

        mvc.perform(put("/api/v1/helpers/me/categories")
                        .header("Authorization", bearer)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"category_ids\":[" + catB + "," + catC + "]}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.categories[*].id", contains((int) catB, (int) catC)));

        assertThat(jdbc.queryForObject(
                "SELECT added_at FROM helper_categories WHERE helper_id = ? AND category_id = ?",
                OffsetDateTime.class, helperId, catB)).isEqualTo(catBPast);

        // Remove catB -> keep catC only
        mvc.perform(put("/api/v1/helpers/me/categories")
                        .header("Authorization", bearer)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"category_ids\":[" + catC + "]}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.categories[*].id", contains((int) catC)));

        // Verify profile & audit log metadata on the replace edit (second audit row)
        mvc.perform(get("/api/v1/helpers/me/profile").header("Authorization", bearer))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.categories[*].id", contains((int) catC)));

        List<String> audits = jdbc.queryForList("""
                SELECT metadata::text
                FROM audit_logs
                WHERE actor_user_id = ? AND action = 'HELPER_SELF_CATEGORIES_UPDATED' AND entity_type = 'HELPER' AND entity_id = ?
                ORDER BY id ASC
                """, String.class, helperId, helperId);
        assertThat(audits).hasSize(3);

        JsonNode firstMeta = objectMapper.readTree(audits.get(0));
        assertThat(firstMeta.path("added").get(0).asLong()).isEqualTo(catB);
        assertThat(firstMeta.path("removed")).isEmpty();
        assertThat(firstMeta.path("withdrawnOffers").asInt()).isZero();

        JsonNode secondMeta = objectMapper.readTree(audits.get(1));
        assertThat(secondMeta.path("added").get(0).asLong()).isEqualTo(catC);
        assertThat(secondMeta.path("removed").get(0).asLong()).isEqualTo(catA);
        assertThat(secondMeta.path("withdrawnOffers").asInt()).isZero();
    }

    @Test
    void putIdenticalSetIsIdempotentWithoutAuditRowOrMutation() throws Exception {
        long helperId = createApprovedHelper();
        long catA = createCategory("IdempA-" + UUID.randomUUID(), true, 1);
        long catB = createCategory("IdempB-" + UUID.randomUUID(), true, 2);

        OffsetDateTime pastA = OffsetDateTime.parse("2025-03-01T08:00:00Z");
        OffsetDateTime pastB = OffsetDateTime.parse("2025-03-02T08:00:00Z");
        jdbc.update("INSERT INTO helper_categories(helper_id, category_id, added_at) VALUES (?, ?, ?)", helperId, catA, pastA);
        jdbc.update("INSERT INTO helper_categories(helper_id, category_id, added_at) VALUES (?, ?, ?)", helperId, catB, pastB);

        String bearer = "Bearer " + token(helperId, "HELPER", appAudience);

        // Send same set in reverse order
        mvc.perform(put("/api/v1/helpers/me/categories")
                        .header("Authorization", bearer)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"category_ids\":[" + catB + "," + catA + "]}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.categories[*].id", contains((int) catA, (int) catB)));

        assertThat(jdbc.queryForObject(
                "SELECT count(*) FROM audit_logs WHERE actor_user_id = ? AND action = 'HELPER_SELF_CATEGORIES_UPDATED'",
                Integer.class, helperId)).isZero();
        assertThat(jdbc.queryForObject(
                "SELECT added_at FROM helper_categories WHERE helper_id = ? AND category_id = ?",
                OffsetDateTime.class, helperId, catA)).isEqualTo(pastA);
        assertThat(jdbc.queryForObject(
                "SELECT added_at FROM helper_categories WHERE helper_id = ? AND category_id = ?",
                OffsetDateTime.class, helperId, catB)).isEqualTo(pastB);
    }

    @Test
    void validationRejectsInvalidPayloadsWithCategoryIdsFieldError() throws Exception {
        long helperId = createApprovedHelper();
        long activeCat = createCategory("ValAct-" + UUID.randomUUID(), true, 1);
        long inactiveCat = createCategory("ValInact-" + UUID.randomUUID(), false, 2);
        jdbc.update("INSERT INTO helper_categories(helper_id, category_id) VALUES (?, ?)", helperId, activeCat);

        String bearer = "Bearer " + token(helperId, "HELPER", appAudience);
        String over100 = LongStream.rangeClosed(1, 101).mapToObj(Long::toString).collect(Collectors.joining(","));

        List<String> invalidBodies = List.of(
                "{}",
                "{\"category_ids\":null}",
                "{\"category_ids\":[]}",
                "{\"category_ids\":[" + activeCat + "," + activeCat + "]}",
                "{\"category_ids\":[0]}",
                "{\"category_ids\":[-5]}",
                "{\"category_ids\":[" + over100 + "]}",
                "{\"category_ids\":[999999999]}",
                "{\"category_ids\":[" + inactiveCat + "]}",
                "{\"category_ids\":[" + activeCat + "," + inactiveCat + "]}"
        );

        for (String body : invalidBodies) {
            mvc.perform(put("/api/v1/helpers/me/categories")
                            .header("Authorization", bearer)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(body))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"))
                    .andExpect(jsonPath("$.fieldErrors[0].field").value("category_ids"));
        }

        // Last category was preserved
        assertThat(jdbc.queryForList(
                "SELECT category_id FROM helper_categories WHERE helper_id = ?", Long.class, helperId))
                .containsExactly(activeCat);
    }

    @Test
    void enforcesOperationalHelperActorAndRoleSecurity() throws Exception {
        long catId = createCategory("AuthCat-" + UUID.randomUUID(), true, 1);

        // Unauthenticated -> 401
        mvc.perform(get("/api/v1/helpers/me/categories")).andExpect(status().isUnauthorized());
        mvc.perform(put("/api/v1/helpers/me/categories")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"category_ids\":[" + catId + "]}"))
                .andExpect(status().isUnauthorized());

        // Customer / Admin roles -> 403
        long custId = createUser("CUSTOMER", "ACTIVE");
        long adminId = createUser("ADMIN", "ACTIVE");
        for (String nonHelperBearer : List.of(
                "Bearer " + token(custId, "CUSTOMER", appAudience),
                "Bearer " + token(adminId, "ADMIN", adminAudience))) {
            mvc.perform(get("/api/v1/helpers/me/categories").header("Authorization", nonHelperBearer))
                    .andExpect(status().isForbidden());
            mvc.perform(put("/api/v1/helpers/me/categories")
                            .header("Authorization", nonHelperBearer)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"category_ids\":[" + catId + "]}"))
                    .andExpect(status().isForbidden());
        }

        // SUSPENDED user, PENDING_APPROVAL, REJECTED, SUSPENDED approval
        long suspendedUser = createHelperWithStates("ACTIVE", "SUSPENDED", "APPROVED");
        long userStatusSuspended = createHelperWithStates("SUSPENDED", "APPROVED", "APPROVED");
        long pendingApproval = createHelperWithStates("ACTIVE", "PENDING_APPROVAL", "IN_REVIEW");
        long rejectedHelper = createHelperWithStates("ACTIVE", "REJECTED", "REJECTED");
        long draftHelper = createHelperWithStates("ACTIVE", "PENDING_APPROVAL", "DRAFT");
        long submittedHelper = createHelperWithStates("ACTIVE", "PENDING_APPROVAL", "SUBMITTED");

        for (long hId : List.of(suspendedUser, userStatusSuspended, pendingApproval, rejectedHelper, draftHelper, submittedHelper)) {
            String bearer = "Bearer " + token(hId, "HELPER", appAudience);
            mvc.perform(get("/api/v1/helpers/me/categories").header("Authorization", bearer))
                    .andExpect(status().isForbidden());
            mvc.perform(put("/api/v1/helpers/me/categories")
                            .header("Authorization", bearer)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"category_ids\":[" + catId + "]}"))
                    .andExpect(status().isForbidden());
        }
    }

    private long createApprovedHelper() {
        long id = createHelperWithStates("ACTIVE", "APPROVED", "APPROVED");
        try {
            var bytes = new ByteArrayOutputStream();
            ImageIO.write(new BufferedImage(1, 1, BufferedImage.TYPE_INT_RGB), "png", bytes);
            for (var type : KycDocumentType.values()) {
                String key = storage.newKey(id, type, "png");
                files.add(key);
                storage.write(key, bytes.toByteArray());
                jdbc.update("""
                        INSERT INTO kyc_documents(helper_id, document_type, object_key, status, original_filename,
                            media_type, size_bytes, sha256, uploaded_at, revision, is_current)
                        VALUES (?, ?, ?, 'APPROVED', 'synthetic.png', 'image/png', ?, ?, now(), 1, true)
                        """, id, type.name(), key, bytes.size(), KycUploadValidator.hash(bytes.toByteArray()));
            }
        } catch (Exception e) {
            throw new IllegalStateException("Synthetic KYC fixture failed", e);
        }
        return id;
    }

    private long createHelperWithStates(String userStatus, String approvalStatus, String kycStatus) {
        long id = createUser("HELPER", userStatus);
        jdbc.update("INSERT INTO helper_profiles(user_id, full_name, approval_status) VALUES (?, 'Category Helper', ?::helper_approval_status)",
                id, approvalStatus);
        jdbc.update("INSERT INTO helper_kyc_applications(helper_id, status) VALUES (?, ?)", id, kycStatus);
        return id;
    }

    private long createUser(String role, String status) {
        long id = jdbc.queryForObject(
                "INSERT INTO users(phone, role, status) VALUES (?, ?::user_role, ?::user_status) RETURNING id",
                Long.class, "hc-" + UUID.randomUUID().toString().substring(0, 16), role, status
        );
        userIds.add(id);
        return id;
    }

    private long createCategory(String name, boolean active, int displayOrder) {
        long id = jdbc.queryForObject(
                "INSERT INTO categories(name, active, display_order) VALUES (?, ?, ?) RETURNING id",
                Long.class, name, active, displayOrder
        );
        categoryIds.add(id);
        return id;
    }

    private String token(long subject, String role, String targetAudience) {
        var claims = JwtClaimsSet.builder()
                .issuer(issuer)
                .audience(List.of(targetAudience))
                .subject(Long.toString(subject))
                .issuedAt(Instant.now().minusSeconds(60))
                .expiresAt(Instant.now().plusSeconds(300))
                .claim("token_type", "access")
                .claim("roles", List.of(role))
                .build();
        return encoder.encode(JwtEncoderParameters.from(JwsHeader.with(MacAlgorithm.HS256).build(), claims)).getTokenValue();
    }
}
