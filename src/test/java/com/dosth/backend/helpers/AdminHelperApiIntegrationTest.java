package com.dosth.backend.helpers;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;

import com.dosth.backend.entity.UserStatus;
import com.dosth.backend.kyc.KycFixtures;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.stream.StreamSupport;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

@SpringBootTest
@AutoConfigureMockMvc
@Transactional
class AdminHelperApiIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private JwtEncoder jwtEncoder;

    @Autowired
    private ObjectMapper objectMapper;

    @Value("${jwt.issuer}")
    private String issuer;

    @Value("${jwt.audience}")
    private String audience;

    @Test
    void adminReceivesDatabaseRecordsWithFrontendContract() throws Exception {
        HelperDirectoryFixtures.Fixture fixture = HelperDirectoryFixtures.insert(jdbcTemplate);

        String body = mockMvc.perform(get("/api/v1/admin/helpers")
                        .header("Authorization", "Bearer " + token("ADMIN", false)))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        JsonNode root = objectMapper.readTree(body);
        assertThat(root.size()).isEqualTo(1);
        assertThat(root.path("data").isArray()).isTrue();

        List<JsonNode> fixtureRows = new ArrayList<>();
        root.path("data").forEach(row -> {
            if (row.path("full_name").asText().startsWith(fixture.marker())) {
                fixtureRows.add(row);
            }
        });
        assertThat(fixtureRows).hasSize(4);
        assertThat(fixtureRows).extracting(row -> row.path("user_id").asLong())
                .containsExactly(fixture.approvedId(), fixture.pendingId(),
                        fixture.rejectedId(), fixture.suspendedId());
        assertThat(fixtureRows).extracting(row -> row.path("approval_status").asText())
                .containsExactly("APPROVED", "PENDING_APPROVAL", "REJECTED", "SUSPENDED");
        assertThat(StreamSupport.stream(root.path("data").spliterator(), false)
                .map(row -> row.path("user_id").asLong()))
                .doesNotContain(fixture.wrongRoleId());

        JsonNode approved = fixtureRows.getFirst();
        Set<String> fieldNames = Set.of("user_id", "full_name", "phone", "photo_object_key",
                "approval_status", "rating_average", "rating_count", "acceptance_rate",
                "approved_at", "created_at", "updated_at", "account_status",
                "total_bookings", "categories", "last_active");
        List<String> actualFields = new ArrayList<>();
        approved.fieldNames().forEachRemaining(actualFields::add);
        assertThat(actualFields).containsExactlyInAnyOrderElementsOf(fieldNames);
        assertThat(approved.path("full_name").asText()).endsWith("-approved");
        assertThat(approved.path("account_status").asText()).isEqualTo("SUSPENDED");
        assertThat(approved.path("phone").asText()).startsWith("+91");
        assertThat(approved.path("photo_object_key").isNull()).isTrue();
        assertThat(approved.path("rating_average").decimalValue()).isEqualByComparingTo("4.80");
        assertThat(approved.path("rating_count").asInt()).isEqualTo(126);
        assertThat(approved.path("acceptance_rate").decimalValue()).isEqualByComparingTo("92.25");
        assertThat(approved.path("approved_at").asText()).isEqualTo("2026-10-12T04:00:00Z");
        assertThat(approved.path("created_at").asText()).isEqualTo("2026-10-04T08:15:00Z");
        assertThat(approved.path("updated_at").asText()).isEqualTo("2026-10-04T08:15:00Z");
        assertThat(fixtureRows.get(1).path("approved_at").isNull()).isTrue();
    }

    @ParameterizedTest
    @EnumSource(UserStatus.class)
    void directoryKeepsAccountStatusSeparateFromEveryApprovalState(UserStatus accountStatus) throws Exception {
        var fixture = HelperDirectoryFixtures.insert(jdbcTemplate);
        List<Long> ids = List.of(fixture.approvedId(), fixture.pendingId(),
                fixture.rejectedId(), fixture.suspendedId());
        jdbcTemplate.update("UPDATE users SET status = CAST(? AS user_status) WHERE id IN (?, ?, ?, ?)",
                accountStatus.name(), ids.get(0), ids.get(1), ids.get(2), ids.get(3));

        String body = mockMvc.perform(get("/api/v1/admin/helpers")
                        .header("Authorization", "Bearer " + token("ADMIN", false)))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        List<JsonNode> rows = StreamSupport.stream(objectMapper.readTree(body).path("data").spliterator(), false)
                .filter(row -> ids.contains(row.path("user_id").asLong())).toList();

        assertThat(rows).extracting(row -> row.path("user_id").asLong()).containsExactlyElementsOf(ids);
        assertThat(rows).allSatisfy(row ->
                assertThat(row.path("account_status").asText()).isEqualTo(accountStatus.name()));
        assertThat(rows).extracting(row -> row.path("approval_status").asText())
                .containsExactly("APPROVED", "PENDING_APPROVAL", "REJECTED", "SUSPENDED");
    }

    @ParameterizedTest
    @EnumSource(UserStatus.class)
    void detailKeepsAccountStatusSeparateFromEveryApprovalState(UserStatus accountStatus) throws Exception {
        var fixture = HelperDirectoryFixtures.insert(jdbcTemplate);
        List<Long> ids = List.of(fixture.approvedId(), fixture.pendingId(),
                fixture.rejectedId(), fixture.suspendedId());
        List<String> approvals = List.of("APPROVED", "PENDING_APPROVAL", "REJECTED", "SUSPENDED");
        String admin = "Bearer " + token("ADMIN", false);
        for (int i = 0; i < ids.size(); i++) {
            long id = ids.get(i);
            jdbcTemplate.update("UPDATE users SET status = CAST(? AS user_status) WHERE id = ?",
                    accountStatus.name(), id);
            mockMvc.perform(get("/api/v1/admin/helpers/{id}", id).header("Authorization", admin))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.user_id").value(id))
                    .andExpect(jsonPath("$.account_status").value(accountStatus.name()))
                    .andExpect(jsonPath("$.approval_status").value(approvals.get(i)));
        }
    }

    @Test
    void missingAndInvalidTokensAreUnauthorized() throws Exception {
        mockMvc.perform(get("/api/v1/admin/helpers"))
                .andExpect(status().isUnauthorized());
        mockMvc.perform(get("/api/v1/admin/helpers")
                        .header("Authorization", "Bearer invalid"))
                .andExpect(status().isUnauthorized());
        mockMvc.perform(get("/api/v1/admin/helpers")
                        .header("Authorization", "Bearer " + token("ADMIN", true)))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void nonAdminTokenIsForbidden() throws Exception {
        mockMvc.perform(get("/api/v1/admin/helpers")
                        .header("Authorization", "Bearer " + token("CUSTOMER", false)))
                .andExpect(status().isForbidden());
    }

    @Test
    void directoryAndDetailIncludeCompletedBookingsCategoriesAndLastActive() throws Exception {
        var fixture = HelperDirectoryFixtures.insert(jdbcTemplate);
        long helperId = fixture.approvedId();
        long emptyHelperId = fixture.pendingId();
        long customerId = KycFixtures.user(jdbcTemplate, "CUSTOMER", "ACTIVE");

        long activeCat1 = jdbcTemplate.queryForObject(
                "INSERT INTO categories (name, active, display_order) VALUES ('Helper Audit Cat A', true, 1) RETURNING id",
                Long.class);
        long activeCat2 = jdbcTemplate.queryForObject(
                "INSERT INTO categories (name, active, display_order) VALUES ('Helper Audit Cat B', true, 2) RETURNING id",
                Long.class);
        long inactiveCat = jdbcTemplate.queryForObject(
                "INSERT INTO categories (name, active, display_order) VALUES ('Helper Audit Inactive', false, 0) RETURNING id",
                Long.class);

        jdbcTemplate.update("INSERT INTO helper_categories (helper_id, category_id) VALUES (?, ?), (?, ?), (?, ?)",
                helperId, activeCat2, helperId, activeCat1, helperId, inactiveCat);

        for (String status : List.of("COMPLETED", "PAID", "CANCELLED", "ASSIGNED", "STARTED", "DISPUTED")) {
            jdbcTemplate.update("""
                    INSERT INTO bookings (
                        customer_id, helper_id, category_id, booking_type, status,
                        address_text, service_location, estimated_hours, hourly_rate_snapshot,
                        minimum_hours_snapshot, commission_percent_snapshot, estimate_amount
                    ) VALUES (
                        ?, ?, ?, CAST('INSTANT' AS booking_type), CAST(? AS booking_status),
                        'Test Addr', ST_SetSRID(ST_MakePoint(77.5946, 12.9716), 4326),
                        1.0, 299.00, 1.0, 10.00, 299.00
                    )
                    """, customerId, helperId, activeCat1, status);
        }

        jdbcTemplate.update("""
                INSERT INTO helper_locations (helper_id, location, updated_at)
                VALUES (?, ST_SetSRID(ST_MakePoint(77.5946, 12.9716), 4326), TIMESTAMPTZ '2026-12-15T10:00:00Z')
                """, helperId);

        String admin = "Bearer " + token("ADMIN", false);

        mockMvc.perform(get("/api/v1/admin/helpers/{id}", helperId).header("Authorization", admin))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total_bookings").value(2))
                .andExpect(jsonPath("$.categories[0]").value("Helper Audit Cat A"))
                .andExpect(jsonPath("$.categories[1]").value("Helper Audit Cat B"))
                .andExpect(jsonPath("$.categories.length()").value(2))
                .andExpect(jsonPath("$.last_active").value("2026-12-15T10:00:00Z"));

        mockMvc.perform(get("/api/v1/admin/helpers/{id}", emptyHelperId).header("Authorization", admin))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total_bookings").value(0))
                .andExpect(jsonPath("$.categories.length()").value(0))
                .andExpect(jsonPath("$.last_active").value("2026-10-03T08:15:00Z"));

        String listBody = mockMvc.perform(get("/api/v1/admin/helpers").header("Authorization", admin))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        JsonNode listRow = StreamSupport.stream(objectMapper.readTree(listBody).path("data").spliterator(), false)
                .filter(row -> row.path("user_id").asLong() == helperId)
                .findFirst()
                .orElseThrow();

        assertThat(listRow.path("total_bookings").asLong()).isEqualTo(2L);
        assertThat(listRow.path("categories")).hasSize(2);
        assertThat(listRow.path("last_active").asText()).isEqualTo("2026-12-15T10:00:00Z");
    }

    private String token(String role, boolean expired) {
        Instant now = Instant.now();
        JwtClaimsSet claims = JwtClaimsSet.builder()
                .issuer(issuer)
                .subject(Long.toString(KycFixtures.user(jdbcTemplate, role, "ACTIVE")))
                .audience(List.of(audience))
                .issuedAt(expired ? now.minusSeconds(120) : now)
                .expiresAt(expired ? now.minusSeconds(60) : now.plusSeconds(900))
                .claim("token_type", "access")
                .claim("roles", List.of(role))
                .build();
        return jwtEncoder.encode(JwtEncoderParameters.from(
                JwsHeader.with(MacAlgorithm.HS256).build(), claims)).getTokenValue();
    }
}
