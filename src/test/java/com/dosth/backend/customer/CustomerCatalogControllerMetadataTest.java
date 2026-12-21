package com.dosth.backend.customer;

import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.dosth.backend.Controller.CustomerCatalogController;
import com.dosth.backend.common.exception.ApiException;
import com.dosth.backend.common.exception.GlobalExceptionHandler;
import com.dosth.backend.dto.CustomerMobileDtos.CategoryItemResponse;
import com.dosth.backend.dto.CustomerMobileDtos.TaskItemResponse;
import com.dosth.backend.service.CustomerCatalogService;
import java.math.BigDecimal;
import java.util.List;
import org.hamcrest.Matchers;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

@ExtendWith(MockitoExtension.class)
class CustomerCatalogControllerMetadataTest {

    @Mock
    private CustomerCatalogService catalogService;

    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        mockMvc = MockMvcBuilders
                .standaloneSetup(new CustomerCatalogController(catalogService))
                .setControllerAdvice(new GlobalExceptionHandler())
                .build();
    }

    @Test
    void getCategoriesPreservesLegacyFieldsAndExposesMediaMetadata() throws Exception {
        when(catalogService.listCategories()).thenReturn(List.of(
                new CategoryItemResponse(
                        12L,
                        "Painting",
                        "Professional painting services",
                        true,
                        new BigDecimal("299.00"),
                        new BigDecimal("1.00"),
                        "/api/v1/catalog-media/categories/12/image?v=abc123",
                        5
                ),
                new CategoryItemResponse(
                        1L,
                        "Cleaning",
                        "Home cleaning",
                        true,
                        new BigDecimal("249.00"),
                        new BigDecimal("1.00")
                )
        ));

        mockMvc.perform(get("/api/v1/categories"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].id").value(12))
                .andExpect(jsonPath("$[0].name").value("Painting"))
                .andExpect(jsonPath("$[0].description").value("Professional painting services"))
                .andExpect(jsonPath("$[0].active").value(true))
                .andExpect(jsonPath("$[0].startingHourlyRate").value(299.0))
                .andExpect(jsonPath("$[0].minimumHours").value(1.0))
                .andExpect(jsonPath("$[0].imageUrl").value("/api/v1/catalog-media/categories/12/image?v=abc123"))
                .andExpect(jsonPath("$[0].displayOrder").value(5))
                .andExpect(jsonPath("$[1].id").value(1))
                .andExpect(jsonPath("$[1].imageUrl").value(Matchers.nullValue()))
                .andExpect(jsonPath("$[1].displayOrder").value(0));
    }

    @Test
    void getCategoryTasksPreservesLegacyFieldsAndExposesMediaMetadata() throws Exception {
        when(catalogService.listTasks(12L, null)).thenReturn(List.of(
                new TaskItemResponse(
                        101L,
                        12L,
                        "Interior Painting",
                        "Interior wall painting",
                        true,
                        "/api/v1/catalog-media/tasks/101/image?v=abc123",
                        1
                ),
                new TaskItemResponse(
                        102L,
                        12L,
                        "Exterior Painting",
                        "Exterior wall painting",
                        true
                )
        ));

        mockMvc.perform(get("/api/v1/categories/12/tasks"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].id").value(101))
                .andExpect(jsonPath("$[0].categoryId").value(12))
                .andExpect(jsonPath("$[0].name").value("Interior Painting"))
                .andExpect(jsonPath("$[0].description").value("Interior wall painting"))
                .andExpect(jsonPath("$[0].active").value(true))
                .andExpect(jsonPath("$[0].imageUrl").value("/api/v1/catalog-media/tasks/101/image?v=abc123"))
                .andExpect(jsonPath("$[0].displayOrder").value(1))
                .andExpect(jsonPath("$[1].id").value(102))
                .andExpect(jsonPath("$[1].imageUrl").value(Matchers.nullValue()))
                .andExpect(jsonPath("$[1].displayOrder").value(0));
    }

    @Test
    void getCategoryTasksReturnsEmptyArrayAndHandlesMissingCategory() throws Exception {
        when(catalogService.listTasks(1L, null)).thenReturn(List.of());
        when(catalogService.listTasks(999L, null))
                .thenThrow(new ApiException(HttpStatus.NOT_FOUND, "CATEGORY_NOT_FOUND", "Category not found"));

        mockMvc.perform(get("/api/v1/categories/1/tasks"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", Matchers.hasSize(0)));

        mockMvc.perform(get("/api/v1/categories/999/tasks"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("CATEGORY_NOT_FOUND"));
    }
}
