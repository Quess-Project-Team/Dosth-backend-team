package com.dosth.backend.legal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.options;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.dosth.backend.admin.AdminTestSupport;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

@SpringBootTest
@AutoConfigureMockMvc
class LegalDocumentControllerTest {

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

    private final List<Long> createdUserIds = new ArrayList<>();

    @AfterEach
    void tearDown() {
        jdbcTemplate.update("UPDATE legal_documents SET content = '', version = 0, updated_at = NULL, updated_by = NULL");
        jdbcTemplate.update("DELETE FROM audit_logs WHERE entity_type = 'legal_documents'");
        for (Long userId : createdUserIds) {
            jdbcTemplate.update("DELETE FROM admin_credentials WHERE user_id = ?", userId);
            jdbcTemplate.update("DELETE FROM users WHERE id = ?", userId);
        }
        createdUserIds.clear();
    }

    @Test
    void migrationSeedsFourEmptyDocumentsAtVersionZero() {
        List<Map<String, Object>> rows = jdbcTemplate.queryForList(
                "SELECT audience, doc_type, content, version, updated_at, updated_by FROM legal_documents ORDER BY audience, doc_type"
        );
        assertThat(rows).hasSize(4);
        assertThat(rows).allSatisfy(row -> {
            assertThat(row.get("content")).isEqualTo("");
            assertThat(((Number) row.get("version")).intValue()).isZero();
            assertThat(row.get("updated_at")).isNull();
            assertThat(row.get("updated_by")).isNull();
        });
    }

    @ParameterizedTest
    @CsvSource({
            "customer,terms",
            "customer,privacy",
            "helper,terms",
            "helper,privacy"
    })
    void publicGetReturns404WhileUnpublished(String audience, String type) throws Exception {
        mockMvc.perform(get("/api/v1/public/legal/{audience}/{type}", audience, type))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.status").value(404))
                .andExpect(jsonPath("$.code").value("LEGAL_CONTENT_NOT_PUBLISHED"));
    }

    @ParameterizedTest
    @CsvSource({
            "customer,terms,Terms and Conditions",
            "CUSTOMER,PRIVACY,Privacy Policy",
            "helper,terms,Terms and Conditions",
            "Helper,Privacy,Privacy Policy"
    })
    void publicGetReturns200WithCachingAndConditional304WithoutToken(
            String audience,
            String type,
            String expectedTitle
    ) throws Exception {
        String adminToken = createAdminAndToken();
        String expectedAudience = audience.toLowerCase();
        String expectedType = type.toLowerCase();
        String body = objectMapper.writeValueAsString(Map.of(
                "content", "# " + expectedTitle + "\n\nEffective immediately.",
                "expectedVersion", 0
        ));

        mockMvc.perform(put("/api/v1/admin/legal/{audience}/{type}", audience, type)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isOk());

        MvcResult firstResult = mockMvc.perform(get("/api/v1/public/legal/{audience}/{type}", audience, type))
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, containsString("public")))
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, containsString("max-age=300")))
                .andExpect(header().exists(HttpHeaders.ETAG))
                .andExpect(jsonPath("$.audience").value(expectedAudience))
                .andExpect(jsonPath("$.type").value(expectedType))
                .andExpect(jsonPath("$.title").value(expectedTitle))
                .andExpect(jsonPath("$.content").value("# " + expectedTitle + "\n\nEffective immediately."))
                .andExpect(jsonPath("$.version").value(1))
                .andExpect(jsonPath("$.updatedAt").isNotEmpty())
                .andReturn();

        String eTag = firstResult.getResponse().getHeader(HttpHeaders.ETAG);
        assertThat(eTag).isNotBlank();

        mockMvc.perform(get("/api/v1/public/legal/{audience}/{type}", audience, type)
                        .header(HttpHeaders.IF_NONE_MATCH, eTag))
                .andExpect(status().isNotModified())
                .andExpect(header().string(HttpHeaders.ETAG, eTag))
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, containsString("public")))
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, containsString("max-age=300")));

        mockMvc.perform(get("/api/v1/public/legal/{audience}/{type}", audience, type)
                        .header(HttpHeaders.IF_NONE_MATCH, "\"stale-etag\""))
                .andExpect(status().isOk());
    }

    @Test
    void publicGetRejectsInvalidAudienceAndTypeWith400() throws Exception {
        mockMvc.perform(get("/api/v1/public/legal/vendor/terms"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value(400))
                .andExpect(jsonPath("$.code").value("INVALID_PARAMETER"));

        mockMvc.perform(get("/api/v1/public/legal/customer/cookies"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value(400))
                .andExpect(jsonPath("$.code").value("INVALID_PARAMETER"));
    }

    @Test
    void corsAllowsIfNoneMatchAndExposesEtag() throws Exception {
        mockMvc.perform(options("/api/v1/public/legal/versions")
                        .header(HttpHeaders.ORIGIN, "http://localhost:5174")
                        .header(HttpHeaders.ACCESS_CONTROL_REQUEST_METHOD, "GET")
                        .header(HttpHeaders.ACCESS_CONTROL_REQUEST_HEADERS, "If-None-Match"))
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.ACCESS_CONTROL_ALLOW_HEADERS, containsString("If-None-Match")));

        mockMvc.perform(get("/api/v1/public/legal/versions")
                        .header(HttpHeaders.ORIGIN, "http://localhost:5174"))
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.ACCESS_CONTROL_EXPOSE_HEADERS, containsString("ETag")));
    }

    private String createAdminAndToken() {
        long adminId = AdminTestSupport.createAdminUser(jdbcTemplate, AdminTestSupport.nextUsername(), "ACTIVE");
        createdUserIds.add(adminId);
        return AdminTestSupport.generateToken(jwtEncoder, issuer, adminAudience, adminId, "ADMIN");
    }
}
