package com.dosth.backend.legal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.hasSize;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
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
class LegalVersionsControllerTest {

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
    void versionsEndpointReturnsAllFourTracksSavesAndHonoursIfNoneMatch() throws Exception {
        MvcResult initial = mockMvc.perform(get("/api/v1/public/legal/versions"))
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, containsString("public")))
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, containsString("max-age=60")))
                .andExpect(header().exists(HttpHeaders.ETAG))
                .andExpect(jsonPath("$.documents", hasSize(4)))
                .andExpect(jsonPath("$.documents[0].audience").value("customer"))
                .andExpect(jsonPath("$.documents[0].type").value("terms"))
                .andExpect(jsonPath("$.documents[0].version").value(0))
                .andExpect(jsonPath("$.documents[1].audience").value("customer"))
                .andExpect(jsonPath("$.documents[1].type").value("privacy"))
                .andExpect(jsonPath("$.documents[1].version").value(0))
                .andExpect(jsonPath("$.documents[2].audience").value("helper"))
                .andExpect(jsonPath("$.documents[2].type").value("terms"))
                .andExpect(jsonPath("$.documents[2].version").value(0))
                .andExpect(jsonPath("$.documents[3].audience").value("helper"))
                .andExpect(jsonPath("$.documents[3].type").value("privacy"))
                .andExpect(jsonPath("$.documents[3].version").value(0))
                .andReturn();

        String initialETag = initial.getResponse().getHeader(HttpHeaders.ETAG);
        assertThat(initialETag).isNotBlank();

        mockMvc.perform(get("/api/v1/public/legal/versions")
                        .header(HttpHeaders.IF_NONE_MATCH, initialETag))
                .andExpect(status().isNotModified())
                .andExpect(header().string(HttpHeaders.ETAG, initialETag))
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, containsString("max-age=60")));

        long adminId = AdminTestSupport.createAdminUser(jdbcTemplate, AdminTestSupport.nextUsername(), "ACTIVE");
        createdUserIds.add(adminId);
        String adminToken = AdminTestSupport.generateToken(jwtEncoder, issuer, adminAudience, adminId, "ADMIN");

        mockMvc.perform(put("/api/v1/admin/legal/helper/privacy")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "content", "Helper privacy policy v1",
                                "expectedVersion", 0
                        ))))
                .andExpect(status().isOk());

        MvcResult updated = mockMvc.perform(get("/api/v1/public/legal/versions")
                        .header(HttpHeaders.IF_NONE_MATCH, initialETag))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.documents", hasSize(4)))
                .andExpect(jsonPath("$.documents[0].version").value(0))
                .andExpect(jsonPath("$.documents[1].version").value(0))
                .andExpect(jsonPath("$.documents[2].version").value(0))
                .andExpect(jsonPath("$.documents[3].audience").value("helper"))
                .andExpect(jsonPath("$.documents[3].type").value("privacy"))
                .andExpect(jsonPath("$.documents[3].version").value(1))
                .andExpect(jsonPath("$.documents[3].updatedAt").isNotEmpty())
                .andReturn();

        String updatedETag = updated.getResponse().getHeader(HttpHeaders.ETAG);
        assertThat(updatedETag).isNotBlank().isNotEqualTo(initialETag);

        mockMvc.perform(get("/api/v1/public/legal/versions")
                        .header(HttpHeaders.IF_NONE_MATCH, updatedETag))
                .andExpect(status().isNotModified());
    }
}
