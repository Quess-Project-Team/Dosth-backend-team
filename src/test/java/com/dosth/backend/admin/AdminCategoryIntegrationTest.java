package com.dosth.backend.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

@SpringBootTest
@AutoConfigureMockMvc
class AdminCategoryIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JwtEncoder jwtEncoder;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private ObjectMapper objectMapper;

    @Value("${jwt.issuer:dosth-backend}")
    private String issuer;

    @Value("${jwt.audience:dosth-admin}")
    private String adminAudience;

    @Value("${jwt.app-audience:dosth-app}")
    private String appAudience;

    private final List<Long> createdUserIds = new ArrayList<>();
    private final List<Long> createdCategoryIds = new ArrayList<>();
    private final List<Long> createdRateIds = new ArrayList<>();
    private final List<Long> createdBookingIds = new ArrayList<>();

    private Long adminId;
    private String adminToken;

    @BeforeEach
    void setUp() {
        adminId = AdminTestSupport.createAdminUser(jdbcTemplate, AdminTestSupport.nextUsername(), "ACTIVE");
        createdUserIds.add(adminId);
        adminToken = AdminTestSupport.generateToken(jwtEncoder, issuer, adminAudience, adminId, "ADMIN");
    }

    @AfterEach
    void tearDown() {
        for (Long bId : createdBookingIds) {
            jdbcTemplate.update("DELETE FROM bookings WHERE id = ?", bId);
        }
        createdBookingIds.clear();

        for (Long rId : createdRateIds) {
            jdbcTemplate.update("DELETE FROM category_rates WHERE id = ?", rId);
        }
        createdRateIds.clear();

        for (Long cId : createdCategoryIds) {
            jdbcTemplate.update("DELETE FROM helper_categories WHERE category_id = ?", cId);
            jdbcTemplate.update("DELETE FROM tasks WHERE category_id = ?", cId);
            jdbcTemplate.update("DELETE FROM audit_logs WHERE entity_type = 'categories' AND entity_id = ?", cId);
            jdbcTemplate.update("DELETE FROM category_rates WHERE category_id = ?", cId);
            jdbcTemplate.update("DELETE FROM categories WHERE id = ?", cId);
        }
        createdCategoryIds.clear();

        for (Long uid : createdUserIds) {
            jdbcTemplate.update("DELETE FROM helper_categories WHERE helper_id = ?", uid);
            jdbcTemplate.update("DELETE FROM helper_profiles WHERE user_id = ?", uid);
            jdbcTemplate.update("DELETE FROM audit_logs WHERE actor_user_id = ?", uid);
            jdbcTemplate.update("DELETE FROM admin_credentials WHERE user_id = ?", uid);
            jdbcTemplate.update("DELETE FROM users WHERE id = ?", uid);
        }
        createdUserIds.clear();
    }

    @Test
    @DisplayName("C2 - Create category success, trimmed, case-insensitive duplicate 409, validation rules")
    void createCategoryFlow() throws Exception {
        String baseName = AdminTestSupport.nextCategoryName();

        // 1. Valid creation
        MvcResult res = mockMvc.perform(post("/api/v1/admin/categories")
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                            {
                                "name": "  %s  ",
                                "description": "Test Category Description",
                                "active": true
                            }
                            """.formatted(baseName)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.name").value(baseName))
                .andExpect(jsonPath("$.hasRate").value(false))
                .andExpect(jsonPath("$.active").value(true))
                .andReturn();

        JsonNode json = objectMapper.readTree(res.getResponse().getContentAsString());
        Long catId = json.get("id").asLong();
        createdCategoryIds.add(catId);

        // 2. Case-insensitive duplicate name -> 409 Conflict
        mockMvc.perform(post("/api/v1/admin/categories")
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                            {
                                "name": "%s",
                                "description": "Duplicate"
                            }
                            """.formatted(baseName.toLowerCase())))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("CATEGORY_NAME_TAKEN"));

        // 3. Name too short -> 400
        mockMvc.perform(post("/api/v1/admin/categories")
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                            {
                                "name": "A"
                            }
                            """))
                .andExpect(status().isBadRequest());

        // 4. Blank name -> 400
        mockMvc.perform(post("/api/v1/admin/categories")
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                            {
                                "name": "   "
                            }
                            """))
                .andExpect(status().isBadRequest());

        // 5. Audit log verified
        Integer auditCount = jdbcTemplate.queryForObject(
                "SELECT count(*) FROM audit_logs WHERE actor_user_id = ? AND action = 'CATEGORY_CREATED' AND entity_id = ?",
                Integer.class, adminId, catId
        );
        assertThat(auditCount).isGreaterThanOrEqualTo(1);
    }

    @Test
    @DisplayName("C1 - List categories with pagination, active filter, and search escaping")
    void listCategoriesWithFilters() throws Exception {
        String uniquePrefix = AdminTestSupport.nextCategoryName();
        String cat1Name = uniquePrefix + "_Special%One";
        String cat2Name = uniquePrefix + "_Special%Two";

        Long cat1Id = jdbcTemplate.queryForObject(
                "INSERT INTO categories (name, description, active, created_at, updated_at) VALUES (?, 'Desc 1', true, NOW(), NOW()) RETURNING id",
                Long.class, cat1Name
        );
        Long cat2Id = jdbcTemplate.queryForObject(
                "INSERT INTO categories (name, description, active, created_at, updated_at) VALUES (?, 'Desc 2', false, NOW(), NOW()) RETURNING id",
                Long.class, cat2Name
        );
        createdCategoryIds.add(cat1Id);
        createdCategoryIds.add(cat2Id);

        // Filter active=true
        mockMvc.perform(get("/api/v1/admin/categories")
                        .param("q", uniquePrefix)
                        .param("active", "true")
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content.length()").value(1))
                .andExpect(jsonPath("$.content[0].name").value(cat1Name));

        // Filter active=false
        mockMvc.perform(get("/api/v1/admin/categories")
                        .param("q", uniquePrefix)
                        .param("active", "false")
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content.length()").value(1))
                .andExpect(jsonPath("$.content[0].name").value(cat2Name));

        // Search with literal % and _
        mockMvc.perform(get("/api/v1/admin/categories")
                        .param("q", cat1Name)
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content.length()").value(1))
                .andExpect(jsonPath("$.content[0].id").value(cat1Id));
    }

    @Test
    @DisplayName("C3 - Patch category updates, soft deactivation with impact, and audit logs")
    void patchCategoryAndDeactivationImpact() throws Exception {
        String name = AdminTestSupport.nextCategoryName();
        Long catId = jdbcTemplate.queryForObject(
                "INSERT INTO categories (name, description, active, created_at, updated_at) VALUES (?, 'Initial', true, NOW(), NOW()) RETURNING id",
                Long.class, name
        );
        createdCategoryIds.add(catId);

        // Link helper and active booking to verify impact
        long helperId = AdminTestSupport.createHelperUser(jdbcTemplate, "APPROVED");
        createdUserIds.add(helperId);
        jdbcTemplate.update("INSERT INTO helper_categories (helper_id, category_id) VALUES (?, ?)", helperId, catId);

        long custId = AdminTestSupport.createCustomerUser(jdbcTemplate, "ACTIVE");
        createdUserIds.add(custId);
        Long bookingId = jdbcTemplate.queryForObject("""
            INSERT INTO bookings (customer_id, category_id, booking_type, status, address_text, service_location,
                                  estimated_hours, hourly_rate_snapshot, minimum_hours_snapshot, commission_percent_snapshot, estimate_amount, created_at, updated_at)
            VALUES (?, ?, CAST('INSTANT' AS booking_type), CAST('ASSIGNED' AS booking_status), 'Addr',
                    CAST(ST_SetSRID(ST_MakePoint(85.8, 20.2), 4326) AS geography), 1.0, 200, 1.0, 10, 200, NOW(), NOW())
            RETURNING id
            """, Long.class, custId, catId);
        createdBookingIds.add(bookingId);

        // Soft deactivation
        mockMvc.perform(patch("/api/v1/admin/categories/{id}", catId)
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                            {
                                "active": false
                            }
                            """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.active").value(false))
                .andExpect(jsonPath("$.impact.helperCount").value(1))
                .andExpect(jsonPath("$.impact.activeBookingCount").value(1));

        // Check audit log for CATEGORY_DEACTIVATED
        Integer deactCount = jdbcTemplate.queryForObject(
                "SELECT count(*) FROM audit_logs WHERE actor_user_id = ? AND action = 'CATEGORY_DEACTIVATED' AND entity_id = ?",
                Integer.class, adminId, catId
        );
        assertThat(deactCount).isGreaterThanOrEqualTo(1);
    }

    @Test
    @DisplayName("C4 & C5 - Publish rates, rate transitions, snapshot preservation, and validation")
    void publishRatesAndSnapshotPreservation() throws Exception {
        String name = AdminTestSupport.nextCategoryName();
        Long catId = jdbcTemplate.queryForObject(
                "INSERT INTO categories (name, description, active, created_at, updated_at) VALUES (?, 'Rate test', true, NOW(), NOW()) RETURNING id",
                Long.class, name
        );
        createdCategoryIds.add(catId);

        // 1. Publish initial rate
        OffsetDateTime t1 = OffsetDateTime.now(ZoneOffset.UTC).minusSeconds(5);
        mockMvc.perform(post("/api/v1/admin/categories/{id}/rates", catId)
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                            {
                                "hourlyRate": 300.00,
                                "minimumHours": 1.5,
                                "commissionPercent": 10.00,
                                "effectiveFrom": "%s"
                            }
                            """.formatted(t1)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.publishedRate.hourlyRate").value(300.00))
                .andExpect(jsonPath("$.publishedRate.minimumHours").value(1.5))
                .andExpect(jsonPath("$.publishedRate.status").value("CURRENT"));

        // Seed a booking linked to this category with snapshots
        long custId = AdminTestSupport.createCustomerUser(jdbcTemplate, "ACTIVE");
        createdUserIds.add(custId);
        Long bookingId = jdbcTemplate.queryForObject("""
            INSERT INTO bookings (customer_id, category_id, booking_type, status, address_text, service_location,
                                  estimated_hours, hourly_rate_snapshot, minimum_hours_snapshot, commission_percent_snapshot, estimate_amount, created_at, updated_at)
            VALUES (?, ?, CAST('INSTANT' AS booking_type), CAST('COMPLETED' AS booking_status), 'Addr',
                    CAST(ST_SetSRID(ST_MakePoint(85.8, 20.2), 4326) AS geography), 1.5, 300.00, 1.5, 10.00, 450.00, NOW(), NOW())
            RETURNING id
            """, Long.class, custId, catId);
        createdBookingIds.add(bookingId);

        // 2. Publish future scheduled rate
        OffsetDateTime t2 = OffsetDateTime.now(ZoneOffset.UTC).plusDays(5);
        mockMvc.perform(post("/api/v1/admin/categories/{id}/rates", catId)
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                            {
                                "hourlyRate": 400.00,
                                "minimumHours": 2.0,
                                "commissionPercent": 12.00,
                                "effectiveFrom": "%s"
                            }
                            """.formatted(t2)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.publishedRate.status").value("SCHEDULED"));

        // 3. Publishing another rate with effectiveFrom earlier than scheduled t2 must be rejected -> 400
        OffsetDateTime tEarlier = t2.minusDays(1);
        mockMvc.perform(post("/api/v1/admin/categories/{id}/rates", catId)
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                            {
                                "hourlyRate": 450.00,
                                "minimumHours": 1.0,
                                "commissionPercent": 15.00,
                                "effectiveFrom": "%s"
                            }
                            """.formatted(tEarlier)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("RATE_EFFECTIVE_DATE_INVALID"));

        // 4. Invalid minimum hours (e.g. 1.3 is not multiple of 0.5) -> 400
        mockMvc.perform(post("/api/v1/admin/categories/{id}/rates", catId)
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                            {
                                "hourlyRate": 500.00,
                                "minimumHours": 1.3,
                                "commissionPercent": 10.00
                            }
                            """))
                .andExpect(status().isBadRequest());

        // 5. Query rate history C4
        mockMvc.perform(get("/api/v1/admin/categories/{id}/rates", catId)
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(2))
                .andExpect(jsonPath("$[0].status").value("SCHEDULED"))
                .andExpect(jsonPath("$[1].status").value("CURRENT"));

        // 6. Verify existing booking snapshots are completely unchanged
        Map<String, Object> bookingRow = jdbcTemplate.queryForMap(
                "SELECT hourly_rate_snapshot, minimum_hours_snapshot, commission_percent_snapshot, estimate_amount FROM bookings WHERE id = ?",
                bookingId
        );
        assertThat(new BigDecimal(bookingRow.get("hourly_rate_snapshot").toString())).isEqualByComparingTo("300.00");
        assertThat(new BigDecimal(bookingRow.get("minimum_hours_snapshot").toString())).isEqualByComparingTo("1.50");
        assertThat(new BigDecimal(bookingRow.get("commission_percent_snapshot").toString())).isEqualByComparingTo("10.00");
        assertThat(new BigDecimal(bookingRow.get("estimate_amount").toString())).isEqualByComparingTo("450.00");
    }

    @Test
    @DisplayName("C5 - 8-Thread concurrent rate publish ends with exactly one open rate")
    void concurrentRatePublishSafety() throws Exception {
        String name = AdminTestSupport.nextCategoryName();
        Long catId = jdbcTemplate.queryForObject(
                "INSERT INTO categories (name, description, active, created_at, updated_at) VALUES (?, 'Concurrent', true, NOW(), NOW()) RETURNING id",
                Long.class, name
        );
        createdCategoryIds.add(catId);

        int threads = 8;
        ExecutorService executor = Executors.newFixedThreadPool(threads);
        List<Callable<Integer>> tasks = new ArrayList<>();

        for (int i = 1; i <= threads; i++) {
            final int index = i;
            tasks.add(() -> {
                // Each thread publishes with its own offset to avoid exact effective_from collisions
                OffsetDateTime eff = OffsetDateTime.now(ZoneOffset.UTC).plusMinutes(index * 2);
                String body = """
                    {
                        "hourlyRate": %d.00,
                        "minimumHours": 1.0,
                        "commissionPercent": 10.00,
                        "effectiveFrom": "%s"
                    }
                    """.formatted(200 + index * 10, eff);

                MvcResult res = mockMvc.perform(post("/api/v1/admin/categories/{id}/rates", catId)
                                .header("Authorization", "Bearer " + adminToken)
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(body))
                        .andReturn();
                return res.getResponse().getStatus();
            });
        }

        List<Future<Integer>> futures = executor.invokeAll(tasks);
        executor.shutdown();

        // Exactly one rate must have effective_to IS NULL
        Integer openRateCount = jdbcTemplate.queryForObject(
                "SELECT count(*) FROM category_rates WHERE category_id = ? AND effective_to IS NULL",
                Integer.class,
                catId
        );
        assertThat(openRateCount).isEqualTo(1);
    }

    @Test
    @DisplayName("C6 - Rejects numeric-only and special-character-only category names on create and update (Bug_054, Bug_055)")
    void rejectsInvalidCategoryNamesOnCreateAndUpdate() throws Exception {
        String validName = AdminTestSupport.nextCategoryName();
        MvcResult createRes = mockMvc.perform(post("/api/v1/admin/categories")
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "name", validName,
                                "description", "Valid baseline",
                                "active", true
                        ))))
                .andExpect(status().isCreated())
                .andReturn();

        Long categoryId = objectMapper.readTree(createRes.getResponse().getContentAsString()).get("id").asLong();
        createdCategoryIds.add(categoryId);

        List<String> invalidNames = List.of("12345", "00000", "@#$%", "!!!", "---", "123@#$", "", "   ");
        for (String invalidName : invalidNames) {
            mockMvc.perform(post("/api/v1/admin/categories")
                            .header("Authorization", "Bearer " + adminToken)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(objectMapper.writeValueAsString(Map.of(
                                    "name", invalidName,
                                    "description", "Invalid create attempt"
                            ))))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"));

            Integer createdInvalidCount = jdbcTemplate.queryForObject(
                    "SELECT count(*) FROM categories WHERE name = ?",
                    Integer.class,
                    invalidName.trim()
            );
            assertThat(createdInvalidCount).isZero();

            mockMvc.perform(patch("/api/v1/admin/categories/{id}", categoryId)
                            .header("Authorization", "Bearer " + adminToken)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(objectMapper.writeValueAsString(Map.of(
                                    "name", invalidName
                            ))))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"));

            String persistedName = jdbcTemplate.queryForObject(
                    "SELECT name FROM categories WHERE id = ?",
                    String.class,
                    categoryId
            );
            assertThat(persistedName).isEqualTo(validName);
        }
    }

    @Test
    @DisplayName("C7 - Accepts valid alphanumeric, punctuation, whitespace-normalized names and omitted PATCH name")
    void acceptsValidAlphanumericPunctuationNormalizedAndOmittedPatchNames() throws Exception {
        String suffix = AdminTestSupport.nextCategoryName();
        List<Map.Entry<String, String>> validCases = List.of(
                Map.entry("AC Repair 24 " + suffix, "AC Repair 24 " + suffix),
                Map.entry("AC & Refrigerator Repair " + suffix, "AC & Refrigerator Repair " + suffix),
                Map.entry("Deep-Cleaning " + suffix, "Deep-Cleaning " + suffix),
                Map.entry("  Home   Cleaning " + suffix + "  ", "Home Cleaning " + suffix)
        );

        Long lastId = null;
        for (Map.Entry<String, String> testCase : validCases) {
            MvcResult res = mockMvc.perform(post("/api/v1/admin/categories")
                            .header("Authorization", "Bearer " + adminToken)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(objectMapper.writeValueAsString(Map.of(
                                    "name", testCase.getKey(),
                                    "description", "Valid category",
                                    "active", true
                            ))))
                    .andExpect(status().isCreated())
                    .andExpect(jsonPath("$.name").value(testCase.getValue()))
                    .andReturn();

            lastId = objectMapper.readTree(res.getResponse().getContentAsString()).get("id").asLong();
            createdCategoryIds.add(lastId);
        }

        String expectedPreservedName = "Home Cleaning " + suffix;
        mockMvc.perform(patch("/api/v1/admin/categories/{id}", lastId)
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "description", "Updated description only"
                        ))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.name").value(expectedPreservedName))
                .andExpect(jsonPath("$.description").value("Updated description only"));
    }

    @Test
    @DisplayName("Bug_058/059/060 - Admin can update base rate, commission and min hours on inactive category without reactivating or exposing to customer booking")
    void publishRatesOnInactiveCategoryPreservesStatusAndCustomerBlock() throws Exception {
        String inactiveName = AdminTestSupport.nextCategoryName();
        Long inactiveCatId = jdbcTemplate.queryForObject(
                "INSERT INTO categories (name, description, active, created_at, updated_at) VALUES (?, 'Inactive pricing test', false, NOW(), NOW()) RETURNING id",
                Long.class, inactiveName
        );
        createdCategoryIds.add(inactiveCatId);

        OffsetDateTime t0 = OffsetDateTime.now(ZoneOffset.UTC).minusMinutes(10);
        jdbcTemplate.update("""
            INSERT INTO category_rates (category_id, hourly_rate, minimum_hours, commission_percent, effective_from, effective_to, created_at)
            VALUES (?, 250.00, 1.00, 10.00, ?, NULL, NOW())
            """, inactiveCatId, t0);

        // 1. Update base rate (Bug_058)
        OffsetDateTime t1 = OffsetDateTime.now(ZoneOffset.UTC).minusSeconds(30);
        mockMvc.perform(post("/api/v1/admin/categories/{id}/rates", inactiveCatId)
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                            {
                                "hourlyRate": 375.00,
                                "minimumHours": 1.0,
                                "commissionPercent": 10.00,
                                "effectiveFrom": "%s"
                            }
                            """.formatted(t1)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.publishedRate.hourlyRate").value(375.00))
                .andExpect(jsonPath("$.publishedRate.minimumHours").value(1.0))
                .andExpect(jsonPath("$.publishedRate.commissionPercent").value(10.00));

        // 2. Update commission (Bug_059)
        OffsetDateTime t2 = OffsetDateTime.now(ZoneOffset.UTC).minusSeconds(20);
        mockMvc.perform(post("/api/v1/admin/categories/{id}/rates", inactiveCatId)
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                            {
                                "hourlyRate": 375.00,
                                "minimumHours": 1.0,
                                "commissionPercent": 18.50,
                                "effectiveFrom": "%s"
                            }
                            """.formatted(t2)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.publishedRate.commissionPercent").value(18.50));

        // 3. Update minimum hours (Bug_060)
        OffsetDateTime t3 = OffsetDateTime.now(ZoneOffset.UTC).minusSeconds(10);
        mockMvc.perform(post("/api/v1/admin/categories/{id}/rates", inactiveCatId)
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                            {
                                "hourlyRate": 375.00,
                                "minimumHours": 2.5,
                                "commissionPercent": 18.50,
                                "effectiveFrom": "%s"
                            }
                            """.formatted(t3)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.publishedRate.minimumHours").value(2.5));

        // 4. Category remains inactive in DB and admin listing reflects updated currentRate
        Boolean stillActive = jdbcTemplate.queryForObject(
                "SELECT active FROM categories WHERE id = ?", Boolean.class, inactiveCatId
        );
        assertThat(stillActive).isFalse();

        mockMvc.perform(get("/api/v1/admin/categories")
                        .param("q", inactiveName)
                        .param("active", "false")
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content.length()").value(1))
                .andExpect(jsonPath("$.content[0].active").value(false))
                .andExpect(jsonPath("$.content[0].currentRate.hourlyRate").value(375.00))
                .andExpect(jsonPath("$.content[0].currentRate.minimumHours").value(2.5))
                .andExpect(jsonPath("$.content[0].currentRate.commissionPercent").value(18.50));

        // 5. Invalid pricing values still return 400 VALIDATION_ERROR on inactive categories
        mockMvc.perform(post("/api/v1/admin/categories/{id}/rates", inactiveCatId)
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                            {
                                "hourlyRate": -50.00,
                                "minimumHours": 1.0,
                                "commissionPercent": 15.00
                            }
                            """))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"));

        mockMvc.perform(post("/api/v1/admin/categories/{id}/rates", inactiveCatId)
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                            {
                                "hourlyRate": 300.00,
                                "minimumHours": 1.3,
                                "commissionPercent": 15.00
                            }
                            """))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"));

        // 6. Active category pricing updates still succeed
        String activeName = AdminTestSupport.nextCategoryName();
        Long activeCatId = jdbcTemplate.queryForObject(
                "INSERT INTO categories (name, description, active, created_at, updated_at) VALUES (?, 'Active pricing test', true, NOW(), NOW()) RETURNING id",
                Long.class, activeName
        );
        createdCategoryIds.add(activeCatId);

        mockMvc.perform(post("/api/v1/admin/categories/{id}/rates", activeCatId)
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                            {
                                "hourlyRate": 450.00,
                                "minimumHours": 2.0,
                                "commissionPercent": 14.00
                            }
                            """))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.publishedRate.hourlyRate").value(450.00))
                .andExpect(jsonPath("$.publishedRate.minimumHours").value(2.0))
                .andExpect(jsonPath("$.publishedRate.commissionPercent").value(14.00));

        // 7. Regression guard: customer catalog and booking flows still block inactive categories
        long custId = AdminTestSupport.createCustomerUser(jdbcTemplate, "ACTIVE");
        createdUserIds.add(custId);
        String custToken = AdminTestSupport.generateToken(jwtEncoder, issuer, appAudience, custId, "CUSTOMER");

        mockMvc.perform(get("/api/v1/categories/{id}/form-config", inactiveCatId)
                        .header("Authorization", "Bearer " + custToken))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("CATEGORY_NOT_FOUND"));

        mockMvc.perform(post("/api/v1/bookings/estimate")
                        .header("Authorization", "Bearer " + custToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                            {
                                "categoryId": %d,
                                "latitude": 12.9716,
                                "longitude": 77.5946,
                                "estimatedHours": 2.0
                            }
                            """.formatted(inactiveCatId)))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("CATEGORY_NOT_FOUND"));

        mockMvc.perform(post("/api/v1/bookings")
                        .header("Authorization", "Bearer " + custToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                            {
                                "categoryId": %d,
                                "addressText": "123 MG Road",
                                "latitude": 12.9716,
                                "longitude": 77.5946,
                                "estimatedHours": 2.0
                            }
                            """.formatted(inactiveCatId)))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("CATEGORY_NOT_FOUND"));
    }

    @Test
    @DisplayName("Bug_061 - Hard delete unused active/inactive categories, audit log, 404 on repeat, and name reuse")
    void deleteUnusedActiveAndInactiveCategoriesAllowsNameReuseAndReturns404OnSecondDelete() throws Exception {
        // 1. Delete unused active category -> 204, row removed, audit logged
        String activeName = AdminTestSupport.nextCategoryName();
        MvcResult createdRes = mockMvc.perform(post("/api/v1/admin/categories")
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                            {
                                "name": "%s",
                                "description": "Unused active",
                                "active": true
                            }
                            """.formatted(activeName)))
                .andExpect(status().isCreated())
                .andReturn();
        Long activeCatId = objectMapper.readTree(createdRes.getResponse().getContentAsString()).get("id").asLong();
        createdCategoryIds.add(activeCatId);

        mockMvc.perform(delete("/api/v1/admin/categories/{id}", activeCatId)
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isNoContent());

        Integer activeRowCount = jdbcTemplate.queryForObject(
                "SELECT count(*) FROM categories WHERE id = ?", Integer.class, activeCatId
        );
        assertThat(activeRowCount).isZero();

        Integer auditCount = jdbcTemplate.queryForObject(
                "SELECT count(*) FROM audit_logs WHERE actor_user_id = ? AND action = 'CATEGORY_DELETED' AND entity_type = 'categories' AND entity_id = ?",
                Integer.class, adminId, activeCatId
        );
        assertThat(auditCount).isEqualTo(1);

        // 2. Deleting twice -> second call 404
        mockMvc.perform(delete("/api/v1/admin/categories/{id}", activeCatId)
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("CATEGORY_NOT_FOUND"));

        // 3. Name can be reused after delete
        MvcResult recreatedRes = mockMvc.perform(post("/api/v1/admin/categories")
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                            {
                                "name": "%s",
                                "description": "Reused name",
                                "active": true
                            }
                            """.formatted(activeName)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.name").value(activeName))
                .andReturn();
        createdCategoryIds.add(objectMapper.readTree(recreatedRes.getResponse().getContentAsString()).get("id").asLong());

        // 4. Delete unused inactive category -> 204 and row gone
        String inactiveName = AdminTestSupport.nextCategoryName();
        Long inactiveCatId = jdbcTemplate.queryForObject(
                "INSERT INTO categories (name, description, active, created_at, updated_at) VALUES (?, 'Unused inactive', false, NOW(), NOW()) RETURNING id",
                Long.class, inactiveName
        );
        createdCategoryIds.add(inactiveCatId);

        mockMvc.perform(delete("/api/v1/admin/categories/{id}", inactiveCatId)
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isNoContent());

        Integer inactiveRowCount = jdbcTemplate.queryForObject(
                "SELECT count(*) FROM categories WHERE id = ?", Integer.class, inactiveCatId
        );
        assertThat(inactiveRowCount).isZero();
    }

    @Test
    @DisplayName("Bug_061 - Category with only rate rows deletes cleanly with rates; blocking refs return 409 preserving both category and rates")
    void deleteReferencedCategoryReturns409CategoryInUseAndPreservesRow() throws Exception {
        // 1. Category with only category_rates rows (no booking/task/helper refs) -> 204, category & rates removed
        Long rateOnlyCatId = jdbcTemplate.queryForObject(
                "INSERT INTO categories (name, description, active, created_at, updated_at) VALUES (?, 'Rate only', true, NOW(), NOW()) RETURNING id",
                Long.class, AdminTestSupport.nextCategoryName()
        );
        createdCategoryIds.add(rateOnlyCatId);
        jdbcTemplate.update("""
            INSERT INTO category_rates (category_id, hourly_rate, minimum_hours, commission_percent, effective_from, effective_to, created_at)
            VALUES (?, 300.00, 1.00, 15.00, NOW() - INTERVAL '1 day', NOW(), NOW()),
                   (?, 350.00, 1.00, 15.00, NOW(), NULL, NOW())
            """, rateOnlyCatId, rateOnlyCatId);

        mockMvc.perform(delete("/api/v1/admin/categories/{id}", rateOnlyCatId)
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isNoContent());

        assertThat(jdbcTemplate.queryForObject("SELECT count(*) FROM categories WHERE id = ?", Integer.class, rateOnlyCatId)).isZero();
        assertThat(jdbcTemplate.queryForObject("SELECT count(*) FROM category_rates WHERE category_id = ?", Integer.class, rateOnlyCatId)).isZero();
        Integer rateAuditRatesDeleted = jdbcTemplate.queryForObject(
                "SELECT (metadata->>'ratesDeleted')::int FROM audit_logs WHERE actor_user_id = ? AND action = 'CATEGORY_DELETED' AND entity_type = 'categories' AND entity_id = ?",
                Integer.class, adminId, rateOnlyCatId
        );
        assertThat(rateAuditRatesDeleted).isEqualTo(2);

        // 2. Referenced by bookings (+ rate row present) -> 409, BOTH category and rate rows preserved
        Long bookingCatId = jdbcTemplate.queryForObject(
                "INSERT INTO categories (name, description, active, created_at, updated_at) VALUES (?, 'Booking ref', true, NOW(), NOW()) RETURNING id",
                Long.class, AdminTestSupport.nextCategoryName()
        );
        createdCategoryIds.add(bookingCatId);
        jdbcTemplate.update("""
            INSERT INTO category_rates (category_id, hourly_rate, minimum_hours, commission_percent, effective_from, effective_to, created_at)
            VALUES (?, 200.00, 1.00, 10.00, NOW(), NULL, NOW())
            """, bookingCatId);
        long custId = AdminTestSupport.createCustomerUser(jdbcTemplate, "ACTIVE");
        createdUserIds.add(custId);
        Long bookingId = jdbcTemplate.queryForObject("""
            INSERT INTO bookings (customer_id, category_id, booking_type, status, address_text, service_location,
                                  estimated_hours, hourly_rate_snapshot, minimum_hours_snapshot, commission_percent_snapshot, estimate_amount, created_at, updated_at)
            VALUES (?, ?, CAST('INSTANT' AS booking_type), CAST('ASSIGNED' AS booking_status), 'Addr',
                    CAST(ST_SetSRID(ST_MakePoint(85.8, 20.2), 4326) AS geography), 1.0, 200, 1.0, 10, 200, NOW(), NOW())
            RETURNING id
            """, Long.class, custId, bookingCatId);
        createdBookingIds.add(bookingId);

        mockMvc.perform(delete("/api/v1/admin/categories/{id}", bookingCatId)
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("CATEGORY_IN_USE"))
                .andExpect(jsonPath("$.message").value("Category is in use and cannot be deleted. Deactivate it instead."));
        assertThat(jdbcTemplate.queryForObject("SELECT count(*) FROM categories WHERE id = ?", Integer.class, bookingCatId)).isEqualTo(1);
        assertThat(jdbcTemplate.queryForObject("SELECT count(*) FROM category_rates WHERE category_id = ?", Integer.class, bookingCatId)).isEqualTo(1);

        // 3. Referenced by helper_categories (+ rate row present) -> 409, BOTH category and rate rows preserved
        Long helperCatId = jdbcTemplate.queryForObject(
                "INSERT INTO categories (name, description, active, created_at, updated_at) VALUES (?, 'Helper ref', true, NOW(), NOW()) RETURNING id",
                Long.class, AdminTestSupport.nextCategoryName()
        );
        createdCategoryIds.add(helperCatId);
        jdbcTemplate.update("""
            INSERT INTO category_rates (category_id, hourly_rate, minimum_hours, commission_percent, effective_from, effective_to, created_at)
            VALUES (?, 250.00, 1.00, 12.00, NOW(), NULL, NOW())
            """, helperCatId);
        long helperId = AdminTestSupport.createHelperUser(jdbcTemplate, "APPROVED");
        createdUserIds.add(helperId);
        jdbcTemplate.update("INSERT INTO helper_categories (helper_id, category_id) VALUES (?, ?)", helperId, helperCatId);

        mockMvc.perform(delete("/api/v1/admin/categories/{id}", helperCatId)
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("CATEGORY_IN_USE"));
        assertThat(jdbcTemplate.queryForObject("SELECT count(*) FROM categories WHERE id = ?", Integer.class, helperCatId)).isEqualTo(1);
        assertThat(jdbcTemplate.queryForObject("SELECT count(*) FROM category_rates WHERE category_id = ?", Integer.class, helperCatId)).isEqualTo(1);

        // 4. Referenced by tasks (+ rate row present) -> 409, BOTH category and rate rows preserved
        Long taskCatId = jdbcTemplate.queryForObject(
                "INSERT INTO categories (name, description, active, created_at, updated_at) VALUES (?, 'Task ref', true, NOW(), NOW()) RETURNING id",
                Long.class, AdminTestSupport.nextCategoryName()
        );
        createdCategoryIds.add(taskCatId);
        jdbcTemplate.update("""
            INSERT INTO category_rates (category_id, hourly_rate, minimum_hours, commission_percent, effective_from, effective_to, created_at)
            VALUES (?, 275.00, 1.00, 15.00, NOW(), NULL, NOW())
            """, taskCatId);
        jdbcTemplate.update("INSERT INTO tasks (category_id, name, description, active, created_at) VALUES (?, 'Sample Task', 'Task desc', true, NOW())", taskCatId);

        mockMvc.perform(delete("/api/v1/admin/categories/{id}", taskCatId)
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("CATEGORY_IN_USE"));
        assertThat(jdbcTemplate.queryForObject("SELECT count(*) FROM categories WHERE id = ?", Integer.class, taskCatId)).isEqualTo(1);
        assertThat(jdbcTemplate.queryForObject("SELECT count(*) FROM category_rates WHERE category_id = ?", Integer.class, taskCatId)).isEqualTo(1);
    }

    @Test
    @DisplayName("Bug_061 - Category created via POST with initial hourly rate (UI flow) can be deleted")
    void createCategoryWithRateThenDeleteSucceedsWith204() throws Exception {
        String name = AdminTestSupport.nextCategoryName();
        MvcResult createRes = mockMvc.perform(post("/api/v1/admin/categories")
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                            {
                                "name": "%s",
                                "description": "Created like UI with initial rate",
                                "active": true
                            }
                            """.formatted(name)))
                .andExpect(status().isCreated())
                .andReturn();
        Long catId = objectMapper.readTree(createRes.getResponse().getContentAsString()).get("id").asLong();
        createdCategoryIds.add(catId);

        mockMvc.perform(post("/api/v1/admin/categories/{id}/rates", catId)
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                            {
                                "hourlyRate": 350.00,
                                "minimumHours": 1.0,
                                "commissionPercent": 15.00
                            }
                            """))
                .andExpect(status().isCreated());

        mockMvc.perform(delete("/api/v1/admin/categories/{id}", catId)
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isNoContent());

        assertThat(jdbcTemplate.queryForObject("SELECT count(*) FROM categories WHERE id = ?", Integer.class, catId)).isZero();
        assertThat(jdbcTemplate.queryForObject("SELECT count(*) FROM category_rates WHERE category_id = ?", Integer.class, catId)).isZero();
        Integer ratesDeleted = jdbcTemplate.queryForObject(
                "SELECT (metadata->>'ratesDeleted')::int FROM audit_logs WHERE actor_user_id = ? AND action = 'CATEGORY_DELETED' AND entity_id = ?",
                Integer.class, adminId, catId
        );
        assertThat(ratesDeleted).isEqualTo(1);
    }

    @Test
    @DisplayName("Bug_061 - Delete category handles unknown id (404) and enforces admin authentication/role")
    void deleteCategoryHandlesUnknownIdAndEnforcesAdminSecurity() throws Exception {
        Long catId = jdbcTemplate.queryForObject(
                "INSERT INTO categories (name, description, active, created_at, updated_at) VALUES (?, 'Security test', true, NOW(), NOW()) RETURNING id",
                Long.class, AdminTestSupport.nextCategoryName()
        );
        createdCategoryIds.add(catId);

        // Unauthenticated -> 401
        mockMvc.perform(delete("/api/v1/admin/categories/{id}", catId))
                .andExpect(status().isUnauthorized());

        // Customer -> 403
        long custId = AdminTestSupport.createCustomerUser(jdbcTemplate, "ACTIVE");
        createdUserIds.add(custId);
        String custToken = AdminTestSupport.generateToken(jwtEncoder, issuer, appAudience, custId, "CUSTOMER");
        mockMvc.perform(delete("/api/v1/admin/categories/{id}", catId)
                        .header("Authorization", "Bearer " + custToken))
                .andExpect(status().isForbidden());

        // Helper -> 403
        long helperId = AdminTestSupport.createHelperUser(jdbcTemplate, "APPROVED");
        createdUserIds.add(helperId);
        String helperToken = AdminTestSupport.generateToken(jwtEncoder, issuer, appAudience, helperId, "HELPER");
        mockMvc.perform(delete("/api/v1/admin/categories/{id}", catId)
                        .header("Authorization", "Bearer " + helperToken))
                .andExpect(status().isForbidden());

        // Unknown id -> 404
        mockMvc.perform(delete("/api/v1/admin/categories/{id}", 999999999L)
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("CATEGORY_NOT_FOUND"));
    }
}
