package com.dosth.backend.legal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.nullValue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.dosth.backend.admin.AdminTestSupport;
import com.dosth.backend.service.LegalDocumentService;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.test.web.servlet.MockMvc;

@SpringBootTest
@AutoConfigureMockMvc
class AdminLegalControllerTest {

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

    private final List<Long> createdUserIds = new ArrayList<>();

    @AfterEach
    void tearDown() {
        jdbcTemplate.update("UPDATE legal_documents SET content = '', version = 0, updated_at = NULL, updated_by = NULL");
        jdbcTemplate.update("DELETE FROM audit_logs WHERE entity_type = 'legal_documents'");
        for (Long userId : createdUserIds) {
            jdbcTemplate.update("DELETE FROM admin_credentials WHERE user_id = ?", userId);
            jdbcTemplate.update("DELETE FROM helper_profiles WHERE user_id = ?", userId);
            jdbcTemplate.update("DELETE FROM users WHERE id = ?", userId);
        }
        createdUserIds.clear();
    }

    @Test
    void adminGetRequiresAdminAuthAndReturnsAllFourDocuments() throws Exception {
        mockMvc.perform(get("/api/v1/admin/legal"))
                .andExpect(status().isUnauthorized());

        mockMvc.perform(get("/api/v1/admin/legal")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + createCustomerToken()))
                .andExpect(status().isForbidden());

        mockMvc.perform(get("/api/v1/admin/legal")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + createHelperToken()))
                .andExpect(status().isForbidden());

        String adminToken = createAdminToken(createAdminUser());
        mockMvc.perform(get("/api/v1/admin/legal")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, containsString("no-store")))
                .andExpect(jsonPath("$.documents", hasSize(4)))
                .andExpect(jsonPath("$.documents[0].content").value(""))
                .andExpect(jsonPath("$.documents[0].version").value(0))
                .andExpect(jsonPath("$.documents[0].updatedBy").value(nullValue()));
    }

    @Test
    void adminPutRequiresAdminAuthNormalizesTextIncrementsVersionAndWritesAuditWithoutContent() throws Exception {
        String validBody = objectMapper.writeValueAsString(Map.of(
                "content", "  # Terms\r\nLine two\rLine three  ",
                "expectedVersion", 0
        ));

        mockMvc.perform(put("/api/v1/admin/legal/customer/terms")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(validBody))
                .andExpect(status().isUnauthorized());

        mockMvc.perform(put("/api/v1/admin/legal/customer/terms")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + createCustomerToken())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(validBody))
                .andExpect(status().isForbidden());

        mockMvc.perform(put("/api/v1/admin/legal/customer/terms")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + createHelperToken())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(validBody))
                .andExpect(status().isForbidden());

        long adminId = createAdminUser();
        String adminToken = createAdminToken(adminId);

        mockMvc.perform(put("/api/v1/admin/legal/customer/terms")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(validBody))
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, containsString("no-store")))
                .andExpect(jsonPath("$.audience").value("customer"))
                .andExpect(jsonPath("$.type").value("terms"))
                .andExpect(jsonPath("$.content").value("# Terms\nLine two\nLine three"))
                .andExpect(jsonPath("$.version").value(1))
                .andExpect(jsonPath("$.updatedAt").isNotEmpty())
                .andExpect(jsonPath("$.updatedBy").value(adminId));

        List<Map<String, Object>> audits = jdbcTemplate.queryForList(
                "SELECT actor_user_id, action, entity_type, metadata::text AS metadata_text FROM audit_logs WHERE entity_type = 'legal_documents'"
        );
        assertThat(audits).hasSize(1);
        Map<String, Object> audit = audits.get(0);
        assertThat(((Number) audit.get("actor_user_id")).longValue()).isEqualTo(adminId);
        assertThat(audit.get("action")).isEqualTo("LEGAL_DOCUMENT_UPDATED");
        String metadataText = (String) audit.get("metadata_text");
        assertThat(metadataText).contains("customer").contains("terms").contains("1");
        assertThat(metadataText).doesNotContain("Line two").doesNotContain("# Terms");

        // Stale expectedVersion returns 409 LEGAL_VERSION_CONFLICT
        mockMvc.perform(put("/api/v1/admin/legal/customer/terms")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "content", "Attempted overwrite",
                                "expectedVersion", 0
                        ))))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.status").value(409))
                .andExpect(jsonPath("$.code").value("LEGAL_VERSION_CONFLICT"))
                .andExpect(jsonPath("$.message").value("This text was updated by another admin. Reload and try again."));
    }

    @Test
    void adminPutValidatesBlankOverLimitAndExpectedVersion() throws Exception {
        String adminToken = createAdminToken(createAdminUser());

        mockMvc.perform(put("/api/v1/admin/legal/helper/terms")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "content", "   \r\n   ",
                                "expectedVersion", 0
                        ))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"))
                .andExpect(jsonPath("$.fieldErrors[0].field").value("content"));

        String overLimit = "a".repeat(LegalDocumentService.MAX_CONTENT_LENGTH + 1);
        mockMvc.perform(put("/api/v1/admin/legal/helper/terms")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "content", overLimit,
                                "expectedVersion", 0
                        ))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"))
                .andExpect(jsonPath("$.fieldErrors[0].field").value("content"));

        mockMvc.perform(put("/api/v1/admin/legal/helper/terms")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "content", "Valid text",
                                "expectedVersion", -1
                        ))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"))
                .andExpect(jsonPath("$.fieldErrors[0].field").value("expectedVersion"));

        String exactLimit = " " + "b".repeat(LegalDocumentService.MAX_CONTENT_LENGTH) + " ";
        mockMvc.perform(put("/api/v1/admin/legal/helper/terms")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "content", exactLimit,
                                "expectedVersion", 0
                        ))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.version").value(1));
    }

    @Test
    void concurrentPutsWithSameExpectedVersionAllowExactlyOneWinner() throws Exception {
        String token1 = createAdminToken(createAdminUser());
        String token2 = createAdminToken(createAdminUser());

        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch go = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(2);

        try {
            Callable<Integer> call1 = () -> performPut(token1, "Concurrent update 1", 0, ready, go);
            Callable<Integer> call2 = () -> performPut(token2, "Concurrent update 2", 0, ready, go);

            Future<Integer> future1 = pool.submit(call1);
            Future<Integer> future2 = pool.submit(call2);

            assertThat(ready.await(10, TimeUnit.SECONDS)).isTrue();
            go.countDown();

            int status1 = future1.get(15, TimeUnit.SECONDS);
            int status2 = future2.get(15, TimeUnit.SECONDS);

            assertThat(List.of(status1, status2)).containsExactlyInAnyOrder(200, 409);

            Integer finalVersion = jdbcTemplate.queryForObject(
                    "SELECT version FROM legal_documents WHERE audience = 'CUSTOMER' AND doc_type = 'PRIVACY'",
                    Integer.class
            );
            assertThat(finalVersion).isEqualTo(1);
        } finally {
            pool.shutdownNow();
        }
    }

    private int performPut(
            String token,
            String content,
            int expectedVersion,
            CountDownLatch ready,
            CountDownLatch go
    ) throws Exception {
        String body = objectMapper.writeValueAsString(Map.of(
                "content", content,
                "expectedVersion", expectedVersion
        ));
        ready.countDown();
        go.await(10, TimeUnit.SECONDS);
        return mockMvc.perform(put("/api/v1/admin/legal/customer/privacy")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andReturn()
                .getResponse()
                .getStatus();
    }

    private long createAdminUser() {
        long adminId = AdminTestSupport.createAdminUser(jdbcTemplate, AdminTestSupport.nextUsername(), "ACTIVE");
        createdUserIds.add(adminId);
        return adminId;
    }

    private String createAdminToken(long adminId) {
        return AdminTestSupport.generateToken(jwtEncoder, issuer, adminAudience, adminId, "ADMIN");
    }

    private String createCustomerToken() {
        long customerId = AdminTestSupport.createCustomerUser(jdbcTemplate, "ACTIVE");
        createdUserIds.add(customerId);
        return AdminTestSupport.generateToken(jwtEncoder, issuer, appAudience, customerId, "CUSTOMER");
    }

    private String createHelperToken() {
        long helperId = AdminTestSupport.createHelperUser(jdbcTemplate, "APPROVED");
        createdUserIds.add(helperId);
        return AdminTestSupport.generateToken(jwtEncoder, issuer, appAudience, helperId, "HELPER");
    }
}
