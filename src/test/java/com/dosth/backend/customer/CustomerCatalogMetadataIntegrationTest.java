package com.dosth.backend.customer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.transaction.annotation.Transactional;

@SpringBootTest
@AutoConfigureMockMvc
@Transactional
class CustomerCatalogMetadataIntegrationTest {

    private static final String SHA_A = "A".repeat(64);
    private static final String SHA_B = "b".repeat(64);

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private ObjectMapper objectMapper;

    @Test
    @DisplayName("GET /api/v1/categories returns active categories ordered by display_order then id with media URLs and rates")
    void listCategoriesUsesV18MetadataAndDeterministicOrdering() throws Exception {
        String prefix = "cat-meta-" + UUID.randomUUID() + "-";

        Long catSecond = insertCategory(prefix + "second", "Second desc", true, 20, null, null, null, null);
        Long catTieFirst = insertCategory(prefix + "tie-1", "Tie 1 desc", true, 5, "categories/1/hero.png", "image/png", 1024L, SHA_A);
        Long catTieSecond = insertCategory(prefix + "tie-2", "Tie 2 desc", true, 5, null, null, null, null);
        Long catInactive = insertCategory(prefix + "inactive", "Hidden", false, 1, "categories/2/hidden.png", "image/png", 512L, SHA_B);

        jdbc.update("""
            INSERT INTO category_rates(category_id, hourly_rate, minimum_hours, commission_percent, effective_from)
            VALUES (?, ?, ?, ?, now() - interval '1 hour')
            """, catTieFirst, new BigDecimal("349.00"), new BigDecimal("1.50"), new BigDecimal("10.00"));

        MvcResult res = mockMvc.perform(get("/api/v1/categories"))
                .andExpect(status().isOk())
                .andReturn();

        String body = res.getResponse().getContentAsString();
        assertThat(body).doesNotContain("image_object_key").doesNotContain("categories/1/hero.png");

        JsonNode root = objectMapper.readTree(body);
        List<JsonNode> ours = new ArrayList<>();
        for (JsonNode node : root) {
            if (node.get("name").asText().startsWith(prefix)) {
                ours.add(node);
            }
        }

        assertThat(ours).extracting(n -> n.get("id").asLong())
                .containsExactly(catTieFirst, catTieSecond, catSecond);
        assertThat(ours).extracting(n -> n.get("id").asLong()).doesNotContain(catInactive);

        JsonNode first = ours.get(0);
        assertThat(first.get("imageUrl").asText())
                .isEqualTo("/api/v1/catalog-media/categories/" + catTieFirst + "/image?v=" + "a".repeat(64));
        assertThat(first.get("displayOrder").asInt()).isEqualTo(5);
        assertThat(first.get("startingHourlyRate").decimalValue()).isEqualByComparingTo("349.00");
        assertThat(first.get("minimumHours").decimalValue()).isEqualByComparingTo("1.50");

        JsonNode second = ours.get(1);
        assertThat(second.get("imageUrl").isNull()).isTrue();
        assertThat(second.get("displayOrder").asInt()).isEqualTo(5);

        JsonNode third = ours.get(2);
        assertThat(third.get("imageUrl").isNull()).isTrue();
        assertThat(third.get("displayOrder").asInt()).isEqualTo(20);
    }

    @Test
    @DisplayName("GET /api/v1/categories/{id}/tasks filters active tasks, isolates categories, orders deterministically, and handles empty/missing")
    void listTasksUsesV18MetadataAndDeterministicOrdering() throws Exception {
        String prefix = "task-meta-" + UUID.randomUUID() + "-";

        Long catId = insertCategory(prefix + "parent", "Parent", true, 0, null, null, null, null);
        Long otherCatId = insertCategory(prefix + "other", "Other", true, 0, null, null, null, null);
        Long emptyCatId = insertCategory(prefix + "empty", "Empty", true, 0, null, null, null, null);

        Long taskDefault = insertTask(catId, "Default Order Task", "Desc 0", true, 0, null, null, null, null);
        Long taskOrder2 = insertTask(catId, "Later Task", "Desc 2", true, 2, null, null, null, null);
        Long taskOrder1 = insertTask(catId, "Media Task", "Desc 1", true, 1, "tasks/10/photo.jpg", "image/jpeg", 2048L, SHA_B);
        Long taskInactive = insertTask(catId, "Inactive Task", "Hidden", false, 0, null, null, null, null);
        Long taskOtherCat = insertTask(otherCatId, "Other Category Task", "Isolated", true, 0, null, null, null, null);

        MvcResult res = mockMvc.perform(get("/api/v1/categories/{id}/tasks", catId))
                .andExpect(status().isOk())
                .andReturn();

        String body = res.getResponse().getContentAsString();
        assertThat(body).doesNotContain("image_object_key").doesNotContain("tasks/10/photo.jpg");

        JsonNode tasks = objectMapper.readTree(body);
        assertThat(tasks).hasSize(3);
        assertThat(List.of(tasks.get(0).get("id").asLong(), tasks.get(1).get("id").asLong(), tasks.get(2).get("id").asLong()))
                .containsExactly(taskDefault, taskOrder1, taskOrder2);
        assertThat(List.of(taskInactive, taskOtherCat))
                .doesNotContain(tasks.get(0).get("id").asLong(), tasks.get(1).get("id").asLong(), tasks.get(2).get("id").asLong());

        assertThat(tasks.get(0).get("categoryId").asLong()).isEqualTo(catId);
        assertThat(tasks.get(0).get("imageUrl").isNull()).isTrue();
        assertThat(tasks.get(0).get("displayOrder").asInt()).isZero();

        assertThat(tasks.get(1).get("imageUrl").asText())
                .isEqualTo("/api/v1/catalog-media/tasks/" + taskOrder1 + "/image?v=" + SHA_B);
        assertThat(tasks.get(1).get("displayOrder").asInt()).isEqualTo(1);

        // Empty array for category with no active tasks
        mockMvc.perform(get("/api/v1/categories/{id}/tasks", emptyCatId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(0));

        // Missing category -> 404
        mockMvc.perform(get("/api/v1/categories/{id}/tasks", 999999999L))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("CATEGORY_NOT_FOUND"));

        // Invalid category -> 400
        mockMvc.perform(get("/api/v1/categories/{id}/tasks", 0))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_CATEGORY"));
    }

    private Long insertCategory(String name, String description, boolean active, int displayOrder,
            String objectKey, String mediaType, Long sizeBytes, String sha256) {
        return jdbc.queryForObject("""
            INSERT INTO categories(name, description, active, display_order, image_object_key, image_media_type, image_size_bytes, image_sha256)
            VALUES (?, ?, ?, ?, ?, ?, ?, ?)
            RETURNING id
            """, Long.class, name, description, active, displayOrder, objectKey, mediaType, sizeBytes, sha256);
    }

    private Long insertTask(Long categoryId, String name, String description, boolean active, int displayOrder,
            String objectKey, String mediaType, Long sizeBytes, String sha256) {
        return jdbc.queryForObject("""
            INSERT INTO tasks(category_id, name, description, active, display_order, image_object_key, image_media_type, image_size_bytes, image_sha256)
            VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
            RETURNING id
            """, Long.class, categoryId, name, description, active, displayOrder, objectKey, mediaType, sizeBytes, sha256);
    }
}
