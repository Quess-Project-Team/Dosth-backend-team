package com.dosth.backend.profile;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.head;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.dosth.backend.admin.AdminTestSupport;
import com.dosth.backend.service.ProfilePictureService;
import com.dosth.backend.storage.ProfileImageStorage;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@SpringBootTest
@AutoConfigureMockMvc
class ProfilePictureIntegrationTest {

    private static final Path TEST_ROOT = Path.of(
            "target",
            "profile-picture-integration-" + UUID.randomUUID()
    ).toAbsolutePath().normalize();

    @DynamicPropertySource
    static void registerProperties(DynamicPropertyRegistry registry) {
        registry.add("profile.storage.root", TEST_ROOT::toString);
    }

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private JwtEncoder jwtEncoder;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private ProfileImageStorage storage;

    @Autowired
    private ProfilePictureService profilePictureService;

    @Autowired
    private PlatformTransactionManager transactionManager;

    @Value("${jwt.issuer}")
    private String issuer;

    @Value("${jwt.audience}")
    private String adminAudience;

    @Value("${jwt.app-audience}")
    private String appAudience;

    private final List<Long> createdUserIds = new ArrayList<>();

    @BeforeEach
    void ensureIsolatedDatabase() {
        assertThat(jdbcTemplate.queryForObject("SELECT current_database()", String.class))
                .startsWith("dosth_helper_mobile_test_");
    }

    @AfterEach
    void cleanup() throws Exception {
        for (Long uid : createdUserIds) {
            jdbcTemplate.update("DELETE FROM audit_logs WHERE actor_user_id = ? OR entity_id = ?", uid, uid);
            jdbcTemplate.update("DELETE FROM admin_credentials WHERE user_id = ?", uid);
            jdbcTemplate.update("DELETE FROM customer_profiles WHERE user_id = ?", uid);
            jdbcTemplate.update("DELETE FROM helper_profiles WHERE user_id = ?", uid);
            jdbcTemplate.update("DELETE FROM users WHERE id = ?", uid);
        }
        createdUserIds.clear();

        if (Files.exists(TEST_ROOT)) {
            try (var paths = Files.walk(TEST_ROOT)) {
                for (Path p : paths.filter(path -> !path.equals(TEST_ROOT))
                        .sorted(Comparator.reverseOrder())
                        .toList()) {
                    Files.deleteIfExists(p);
                }
            }
        }
    }

    @AfterAll
    static void removeTestRoot() throws Exception {
        if (Files.exists(TEST_ROOT)) {
            try (var paths = Files.walk(TEST_ROOT)) {
                for (Path p : paths.sorted(Comparator.reverseOrder()).toList()) {
                    Files.deleteIfExists(p);
                }
            }
        }
    }

    @Test
    void adminLifecycleUploadReplaceRead304AndIdempotentDelete() throws Exception {
        long adminId = createAdmin();
        String token = adminBearer(adminId);

        mockMvc.perform(get("/api/v1/admin/auth/me").header("Authorization", token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.hasProfilePicture").value(false))
                .andExpect(jsonPath("$.profilePictureVersion").isEmpty());

        mockMvc.perform(get("/api/v1/admin/auth/me/profile-picture").header("Authorization", token))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("PROFILE_PICTURE_NOT_FOUND"));

        // First upload -> 201
        MockMultipartFile first = pngFile(Color.BLUE, 640, 320);
        MvcResult createResult = mockMvc.perform(multipart(HttpMethod.PUT, "/api/v1/admin/auth/me/profile-picture")
                        .file(first)
                        .header("Authorization", token))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.hasProfilePicture").value(true))
                .andExpect(jsonPath("$.profilePictureVersion").isString())
                .andExpect(jsonPath("$.mediaType").value("image/png"))
                .andReturn();

        JsonNode createJson = objectMapper.readTree(createResult.getResponse().getContentAsString());
        String v1 = createJson.path("profilePictureVersion").asText();
        String key1 = jdbcTemplate.queryForObject(
                "SELECT photo_object_key FROM admin_credentials WHERE user_id = ?", String.class, adminId);
        assertThat(key1).startsWith("admins/" + adminId + "/");
        assertThat(storage.exists(key1)).isTrue();

        // /me reflects version
        mockMvc.perform(get("/api/v1/admin/auth/me").header("Authorization", token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.hasProfilePicture").value(true))
                .andExpect(jsonPath("$.profilePictureVersion").value(v1));

        // GET + HEAD + ETag 304
        MvcResult readResult = mockMvc.perform(get("/api/v1/admin/auth/me/profile-picture").header("Authorization", token))
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "private, max-age=0, must-revalidate"))
                .andExpect(header().string("X-Content-Type-Options", "nosniff"))
                .andExpect(content().contentType(MediaType.IMAGE_PNG))
                .andReturn();
        String etag1 = readResult.getResponse().getHeader(HttpHeaders.ETAG);
        assertThat(etag1).isNotBlank();

        BufferedImage served = ImageIO.read(new ByteArrayInputStream(readResult.getResponse().getContentAsByteArray()));
        assertThat(served.getWidth()).isEqualTo(512);
        assertThat(served.getHeight()).isEqualTo(512);

        mockMvc.perform(head("/api/v1/admin/auth/me/profile-picture").header("Authorization", token))
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.ETAG, etag1));

        mockMvc.perform(get("/api/v1/admin/auth/me/profile-picture")
                        .header("Authorization", token)
                        .header(HttpHeaders.IF_NONE_MATCH, etag1))
                .andExpect(status().isNotModified());

        // Replace -> 200 and old key deleted after commit
        MockMultipartFile second = jpegFile(Color.ORANGE, 400, 700);
        mockMvc.perform(multipart(HttpMethod.PUT, "/api/v1/admin/auth/me/profile-picture")
                        .file(second)
                        .header("Authorization", token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.hasProfilePicture").value(true));

        String key2 = jdbcTemplate.queryForObject(
                "SELECT photo_object_key FROM admin_credentials WHERE user_id = ?", String.class, adminId);
        assertThat(key2).isNotEqualTo(key1);
        assertThat(storage.exists(key1)).isFalse();
        assertThat(storage.exists(key2)).isTrue();

        // Idempotent DELETE -> 204
        mockMvc.perform(delete("/api/v1/admin/auth/me/profile-picture").header("Authorization", token))
                .andExpect(status().isNoContent());
        assertThat(storage.exists(key2)).isFalse();

        mockMvc.perform(delete("/api/v1/admin/auth/me/profile-picture").header("Authorization", token))
                .andExpect(status().isNoContent());

        mockMvc.perform(get("/api/v1/admin/auth/me/profile-picture").header("Authorization", token))
                .andExpect(status().isNotFound());

        assertThat(jdbcTemplate.queryForObject(
                "SELECT count(*) FROM audit_logs WHERE actor_user_id = ? AND action = 'ADMIN_PROFILE_PICTURE_UPDATED'",
                Integer.class, adminId)).isEqualTo(2);
        assertThat(jdbcTemplate.queryForObject(
                "SELECT count(*) FROM audit_logs WHERE actor_user_id = ? AND action = 'ADMIN_PROFILE_PICTURE_REMOVED'",
                Integer.class, adminId)).isEqualTo(1);
    }

    @Test
    void customerLifecycleAndCrossUserIsolation() throws Exception {
        long customerA = createCustomer("Customer One");
        long customerB = createCustomer("Customer Two");
        String tokenA = appBearer(customerA, "CUSTOMER");
        String tokenB = appBearer(customerB, "CUSTOMER");

        mockMvc.perform(multipart(HttpMethod.PUT, "/api/v1/customers/me/profile-picture")
                        .file(pngFile(Color.MAGENTA, 300, 300))
                        .header("Authorization", tokenA))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.hasProfilePicture").value(true));

        mockMvc.perform(get("/api/v1/customers/me").header("Authorization", tokenA))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.hasProfilePicture").value(true))
                .andExpect(jsonPath("$.profilePictureVersion").isString());

        // Customer B cannot read Customer A's picture via /me
        mockMvc.perform(get("/api/v1/customers/me/profile-picture").header("Authorization", tokenB))
                .andExpect(status().isNotFound());

        // DELETE removes Customer A's picture
        String keyA = jdbcTemplate.queryForObject(
                "SELECT photo_object_key FROM customer_profiles WHERE user_id = ?", String.class, customerA);
        mockMvc.perform(delete("/api/v1/customers/me/profile-picture").header("Authorization", tokenA))
                .andExpect(status().isNoContent());
        assertThat(storage.exists(keyA)).isFalse();
        mockMvc.perform(get("/api/v1/customers/me").header("Authorization", tokenA))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.hasProfilePicture").value(false))
                .andExpect(jsonPath("$.profilePictureVersion").isEmpty());
    }

    @Test
    void helperLifecyclePublicDiscoveryAndApprovalGating() throws Exception {
        long approvedHelper = createHelper("APPROVED");
        long pendingHelper = createHelper("PENDING_APPROVAL");
        String approvedToken = appBearer(approvedHelper, "HELPER");
        String pendingToken = appBearer(pendingHelper, "HELPER");

        // Both active helpers can upload/read own picture
        mockMvc.perform(multipart(HttpMethod.PUT, "/api/v1/helpers/me/profile-picture")
                        .file(pngFile(Color.CYAN, 500, 500))
                        .header("Authorization", approvedToken))
                .andExpect(status().isCreated());
        mockMvc.perform(multipart(HttpMethod.PUT, "/api/v1/helpers/me/profile-picture")
                        .file(pngFile(Color.YELLOW, 500, 500))
                        .header("Authorization", pendingToken))
                .andExpect(status().isCreated());

        MvcResult selfProfile = mockMvc.perform(get("/api/v1/helpers/me/profile").header("Authorization", approvedToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.has_profile_picture").value(true))
                .andExpect(jsonPath("$.profile_picture_version").isString())
                .andReturn();
        String version = objectMapper.readTree(selfProfile.getResponse().getContentAsString())
                .path("profile_picture_version").asText();

        // Public discovery exposes profilePictureUrl + version instead of raw photoObjectKey
        mockMvc.perform(get("/api/v1/helpers/" + approvedHelper))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.profilePictureUrl").value("/api/v1/public/helpers/" + approvedHelper + "/profile-picture?v=" + version))
                .andExpect(jsonPath("$.profilePictureVersion").value(version))
                .andExpect(jsonPath("$.photoObjectKey").doesNotExist());

        // Anonymous public GET/HEAD + 304 succeeds ONLY for ACTIVE + APPROVED helper
        MvcResult publicGet = mockMvc.perform(get("/api/v1/public/helpers/{id}/profile-picture", approvedHelper)
                        .param("v", version))
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "public, max-age=0, must-revalidate"))
                .andExpect(header().string("X-Content-Type-Options", "nosniff"))
                .andExpect(content().contentType(MediaType.IMAGE_PNG))
                .andReturn();
        String etag = publicGet.getResponse().getHeader(HttpHeaders.ETAG);

        mockMvc.perform(head("/api/v1/public/helpers/{id}/profile-picture", approvedHelper).param("v", version))
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.ETAG, etag));

        mockMvc.perform(get("/api/v1/public/helpers/{id}/profile-picture", approvedHelper)
                        .header(HttpHeaders.IF_NONE_MATCH, etag))
                .andExpect(status().isNotModified());

        // Mismatched version returns 404
        mockMvc.perform(get("/api/v1/public/helpers/{id}/profile-picture", approvedHelper)
                        .param("v", "0000000000000000"))
                .andExpect(status().isNotFound());

        // Pending helper is denied on public delivery -> 404
        mockMvc.perform(get("/api/v1/public/helpers/{id}/profile-picture", pendingHelper))
                .andExpect(status().isNotFound());

        // Suspending approved helper revokes public access -> 404
        jdbcTemplate.update("UPDATE users SET status = 'SUSPENDED' WHERE id = ?", approvedHelper);
        mockMvc.perform(get("/api/v1/public/helpers/{id}/profile-picture", approvedHelper))
                .andExpect(status().isNotFound());
    }

    @Test
    void enforcesRoleIsolationAuthenticationAndValidationErrors() throws Exception {
        long adminId = createAdmin();
        long customerId = createCustomer("Auth Customer");
        long helperId = createHelper("APPROVED");
        String adminToken = adminBearer(adminId);
        String customerToken = appBearer(customerId, "CUSTOMER");
        String helperToken = appBearer(helperId, "HELPER");

        // Unauthenticated -> 401
        mockMvc.perform(get("/api/v1/admin/auth/me/profile-picture")).andExpect(status().isUnauthorized());
        mockMvc.perform(get("/api/v1/customers/me/profile-picture")).andExpect(status().isUnauthorized());
        mockMvc.perform(get("/api/v1/helpers/me/profile-picture")).andExpect(status().isUnauthorized());

        // Cross-role access -> 403
        mockMvc.perform(get("/api/v1/admin/auth/me/profile-picture").header("Authorization", customerToken))
                .andExpect(status().isForbidden());
        mockMvc.perform(get("/api/v1/customers/me/profile-picture").header("Authorization", helperToken))
                .andExpect(status().isForbidden());
        mockMvc.perform(get("/api/v1/customers/me/profile-picture").header("Authorization", adminToken))
                .andExpect(status().isForbidden());
        mockMvc.perform(get("/api/v1/helpers/me/profile-picture").header("Authorization", customerToken))
                .andExpect(status().isForbidden());

        // Wrong multipart part name -> 400 VALIDATION_ERROR
        mockMvc.perform(multipart(HttpMethod.PUT, "/api/v1/customers/me/profile-picture")
                        .file(new MockMultipartFile("avatar", "a.png", "image/png", pngBytes(Color.BLUE, 100, 100)))
                        .header("Authorization", customerToken))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"))
                .andExpect(jsonPath("$.fieldErrors[0].field").value("file"));

        // Non-multipart request -> 415 UNSUPPORTED_MEDIA_TYPE with ApiError envelope
        mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                        .put("/api/v1/customers/me/profile-picture")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}")
                        .header("Authorization", customerToken))
                .andExpect(status().isUnsupportedMediaType())
                .andExpect(jsonPath("$.code").value("UNSUPPORTED_MEDIA_TYPE"));

        // Corrupt image bytes -> 400 VALIDATION_ERROR
        byte[] corruptPng = new byte[] {(byte) 137, 80, 78, 71, 13, 10, 26, 10, 1, 2, 3, 4};
        mockMvc.perform(multipart(HttpMethod.PUT, "/api/v1/customers/me/profile-picture")
                        .file(new MockMultipartFile("file", "bad.png", "image/png", corruptPng))
                        .header("Authorization", customerToken))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"));
    }

    @Test
    void legacyPhotoKeysWithoutMetadataReturn404AndOverwriteCleanly() throws Exception {
        long customerId = createCustomer("Legacy Customer");
        long helperId = createHelper("APPROVED");
        jdbcTemplate.update(
                "UPDATE customer_profiles SET photo_object_key = 'legacy/customer.jpg' WHERE user_id = ?",
                customerId);
        jdbcTemplate.update(
                "UPDATE helper_profiles SET photo_object_key = 'legacy/helper.jpg' WHERE user_id = ?",
                helperId);

        String customerToken = appBearer(customerId, "CUSTOMER");
        mockMvc.perform(get("/api/v1/customers/me").header("Authorization", customerToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.hasProfilePicture").value(false))
                .andExpect(jsonPath("$.profilePictureVersion").isEmpty());
        mockMvc.perform(get("/api/v1/customers/me/profile-picture").header("Authorization", customerToken))
                .andExpect(status().isNotFound());
        mockMvc.perform(get("/api/v1/public/helpers/{id}/profile-picture", helperId))
                .andExpect(status().isNotFound());
        mockMvc.perform(get("/api/v1/helpers/{id}", helperId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.profilePictureUrl").isEmpty())
                .andExpect(jsonPath("$.profilePictureVersion").isEmpty());

        // Uploading overwrites legacy key safely
        mockMvc.perform(multipart(HttpMethod.PUT, "/api/v1/customers/me/profile-picture")
                        .file(pngFile(Color.GREEN, 300, 300))
                        .header("Authorization", customerToken))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.hasProfilePicture").value(true));

        String newKey = jdbcTemplate.queryForObject(
                "SELECT photo_object_key FROM customer_profiles WHERE user_id = ?", String.class, customerId);
        assertThat(newKey).startsWith("customers/" + customerId + "/");
        assertThat(storage.exists(newKey)).isTrue();
    }

    @Test
    void rollbackRemovesNewlyWrittenFileAndPreservesPreviousFile() throws Exception {
        long customerId = createCustomer("Rollback Customer");
        String customerToken = appBearer(customerId, "CUSTOMER");

        mockMvc.perform(multipart(HttpMethod.PUT, "/api/v1/customers/me/profile-picture")
                        .file(pngFile(Color.BLUE, 200, 200))
                        .header("Authorization", customerToken))
                .andExpect(status().isCreated());

        String originalKey = jdbcTemplate.queryForObject(
                "SELECT photo_object_key FROM customer_profiles WHERE user_id = ?", String.class, customerId);
        assertThat(storage.exists(originalKey)).isTrue();

        Jwt jwt = rawJwt(appAudience, customerId, "CUSTOMER");
        MockMultipartFile replacement = pngFile(Color.RED, 250, 250);

        List<String> keysBefore = listStoredFiles();
        new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
            profilePictureService.uploadCustomer(jwt, replacement);
            status.setRollbackOnly();
        });
        List<String> keysAfter = listStoredFiles();

        assertThat(keysAfter).containsExactlyElementsOf(keysBefore);
        assertThat(storage.exists(originalKey)).isTrue();
        assertThat(jdbcTemplate.queryForObject(
                "SELECT photo_object_key FROM customer_profiles WHERE user_id = ?", String.class, customerId))
                .isEqualTo(originalKey);
    }

    @Test
    void helperOwnGetAndHeadWorkInReadOnlyTransactionAcrossLifecycle() throws Exception {
        long helperId = createHelper("APPROVED");
        String token = appBearer(helperId, "HELPER");

        // Before any upload: GET and HEAD return 404 cleanly (not 500 read-only lock failure)
        mockMvc.perform(get("/api/v1/helpers/me/profile-picture").header("Authorization", token))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("PROFILE_PICTURE_NOT_FOUND"));
        mockMvc.perform(head("/api/v1/helpers/me/profile-picture").header("Authorization", token))
                .andExpect(status().isNotFound());

        // Upload picture
        mockMvc.perform(multipart(HttpMethod.PUT, "/api/v1/helpers/me/profile-picture")
                        .file(pngFile(Color.GREEN, 640, 320))
                        .header("Authorization", token))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.hasProfilePicture").value(true));

        // After upload: GET returns 200 with 512x512 PNG bytes, ETag, Cache-Control (from HelperRequestTraceFilter), nosniff
        MvcResult ownGet = mockMvc.perform(get("/api/v1/helpers/me/profile-picture").header("Authorization", token))
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                .andExpect(header().string("X-Content-Type-Options", "nosniff"))
                .andExpect(content().contentType(MediaType.IMAGE_PNG))
                .andReturn();
        String etag = ownGet.getResponse().getHeader(HttpHeaders.ETAG);
        assertThat(etag).isNotBlank();
        BufferedImage decoded = ImageIO.read(new ByteArrayInputStream(ownGet.getResponse().getContentAsByteArray()));
        assertThat(decoded.getWidth()).isEqualTo(512);
        assertThat(decoded.getHeight()).isEqualTo(512);

        // Conditional If-None-Match -> 304, HEAD -> 200 with ETag
        mockMvc.perform(get("/api/v1/helpers/me/profile-picture")
                        .header("Authorization", token)
                        .header(HttpHeaders.IF_NONE_MATCH, etag))
                .andExpect(status().isNotModified());
        mockMvc.perform(head("/api/v1/helpers/me/profile-picture").header("Authorization", token))
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.ETAG, etag));

        // Public GET for ACTIVE+APPROVED helper succeeds with matching bytes
        MvcResult publicGet = mockMvc.perform(get("/api/v1/public/helpers/{id}/profile-picture", helperId))
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "public, max-age=0, must-revalidate"))
                .andExpect(header().string("X-Content-Type-Options", "nosniff"))
                .andReturn();
        assertThat(publicGet.getResponse().getContentAsByteArray())
                .isEqualTo(ownGet.getResponse().getContentAsByteArray());

        // Delete -> 204, subsequent GET -> 404
        mockMvc.perform(delete("/api/v1/helpers/me/profile-picture").header("Authorization", token))
                .andExpect(status().isNoContent());
        mockMvc.perform(get("/api/v1/helpers/me/profile-picture").header("Authorization", token))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("PROFILE_PICTURE_NOT_FOUND"));
    }

    private List<String> listStoredFiles() throws Exception {
        if (!Files.exists(TEST_ROOT)) {
            return List.of();
        }
        try (var stream = Files.walk(TEST_ROOT)) {
            return stream.filter(Files::isRegularFile)
                    .map(p -> TEST_ROOT.relativize(p).toString().replace('\\', '/'))
                    .sorted()
                    .toList();
        }
    }

    private long createAdmin() {
        long id = AdminTestSupport.createAdminUser(jdbcTemplate, AdminTestSupport.nextUsername(), "ACTIVE");
        createdUserIds.add(id);
        return id;
    }

    private long createCustomer(String fullName) {
        long id = AdminTestSupport.createCustomerUser(jdbcTemplate, "ACTIVE");
        jdbcTemplate.update(
                "INSERT INTO customer_profiles (user_id, full_name, created_at, updated_at) VALUES (?, ?, NOW(), NOW())",
                id, fullName);
        createdUserIds.add(id);
        return id;
    }

    private long createHelper(String approvalStatus) {
        long id = AdminTestSupport.createHelperUser(jdbcTemplate, approvalStatus);
        createdUserIds.add(id);
        return id;
    }

    private String adminBearer(long userId) {
        return "Bearer " + rawJwt(adminAudience, userId, "ADMIN").getTokenValue();
    }

    private String appBearer(long userId, String role) {
        return "Bearer " + rawJwt(appAudience, userId, role).getTokenValue();
    }

    private Jwt rawJwt(String aud, long userId, String role) {
        Instant now = Instant.now();
        JwtClaimsSet claims = JwtClaimsSet.builder()
                .issuer(issuer)
                .subject(Long.toString(userId))
                .audience(List.of(aud))
                .issuedAt(now)
                .expiresAt(now.plusSeconds(900))
                .claim("token_type", "access")
                .claim("roles", List.of(role))
                .claim("tv", 0L)
                .build();
        return jwtEncoder.encode(JwtEncoderParameters.from(JwsHeader.with(MacAlgorithm.HS256).build(), claims));
    }

    private static MockMultipartFile pngFile(Color color, int width, int height) throws Exception {
        return new MockMultipartFile("file", "photo.png", "image/png", pngBytes(color, width, height));
    }

    private static MockMultipartFile jpegFile(Color color, int width, int height) throws Exception {
        BufferedImage img = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = img.createGraphics();
        g.setColor(color);
        g.fillRect(0, 0, width, height);
        g.dispose();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageIO.write(img, "jpg", out);
        return new MockMultipartFile("file", "photo.jpg", "image/jpeg", out.toByteArray());
    }

    private static byte[] pngBytes(Color color, int width, int height) throws Exception {
        BufferedImage img = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = img.createGraphics();
        g.setColor(color);
        g.fillRect(0, 0, width, height);
        g.dispose();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageIO.write(img, "png", out);
        return out.toByteArray();
    }
}
