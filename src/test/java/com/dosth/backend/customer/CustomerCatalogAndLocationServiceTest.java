package com.dosth.backend.customer;

import com.dosth.backend.common.exception.ApiException;
import com.dosth.backend.dto.CustomerMobileDtos.*;
import com.dosth.backend.repository.CustomerCatalogRepository;
import com.dosth.backend.service.CustomerCatalogService;
import com.dosth.backend.service.CustomerLocationService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class CustomerCatalogAndLocationServiceTest {

    @Mock
    private CustomerCatalogRepository catalogRepository;

    @InjectMocks
    private CustomerCatalogService catalogService;

    private final CustomerLocationService locationService = new CustomerLocationService();

    @Test
    void listCategoriesReturnsActiveCategories() {
        CategoryItemResponse cat = new CategoryItemResponse(
                1L, "Cleaning", "Home cleaning services", true,
                new BigDecimal("299.00"), new BigDecimal("2.00")
        );
        when(catalogRepository.listActiveCategories()).thenReturn(List.of(cat));

        List<CategoryItemResponse> result = catalogService.listCategories();

        assertThat(result).hasSize(1);
        assertThat(result.getFirst().name()).isEqualTo("Cleaning");
        assertThat(result.getFirst().imageUrl()).isNull();
        assertThat(result.getFirst().displayOrder()).isZero();
    }

    @Test
    void listCategoriesSortsByDisplayOrderThenIdAndPreservesMediaMetadata() {
        CategoryItemResponse unconfigured = new CategoryItemResponse(
                10L, "Cleaning", "Home cleaning", true,
                new BigDecimal("299.00"), new BigDecimal("1.00")
        );
        CategoryItemResponse painting = new CategoryItemResponse(
                12L, "Painting", "Professional painting", true,
                new BigDecimal("399.00"), new BigDecimal("2.00"),
                "/api/v1/catalog-media/categories/12/image?v=abc123", 5
        );
        CategoryItemResponse tieLowerId = new CategoryItemResponse(
                8L, "Errands", "Quick errands", true,
                new BigDecimal("199.00"), new BigDecimal("1.00"),
                null, 5
        );
        when(catalogRepository.listActiveCategories()).thenReturn(List.of(painting, unconfigured, tieLowerId));

        List<CategoryItemResponse> result = catalogService.listCategories();

        assertThat(result).extracting(CategoryItemResponse::id).containsExactly(10L, 8L, 12L);
        assertThat(result.get(0).imageUrl()).isNull();
        assertThat(result.get(0).displayOrder()).isZero();
        assertThat(result.get(2).imageUrl()).isEqualTo("/api/v1/catalog-media/categories/12/image?v=abc123");
        assertThat(result.get(2).startingHourlyRate()).isEqualByComparingTo("399.00");
        assertThat(result.get(2).minimumHours()).isEqualByComparingTo("2.00");
    }

    @Test
    void listTasksSortsByDisplayOrderThenIdAndPreservesFields() {
        CategoryItemResponse parent = new CategoryItemResponse(
                12L, "Painting", "Professional painting", true,
                new BigDecimal("299.00"), new BigDecimal("1.00")
        );
        TaskItemResponse second = new TaskItemResponse(
                102L, 12L, "Exterior Painting", "Exterior walls", true,
                null, 2
        );
        TaskItemResponse firstTie = new TaskItemResponse(
                100L, 12L, "Touch-up", "Small touch-up", true
        );
        TaskItemResponse firstMedia = new TaskItemResponse(
                101L, 12L, "Interior Painting", "Interior wall painting", true,
                "/api/v1/catalog-media/tasks/101/image?v=abc123", 1
        );
        when(catalogRepository.findCategoryById(12L)).thenReturn(Optional.of(parent));
        when(catalogRepository.listTasksForCategory(12L)).thenReturn(List.of(second, firstMedia, firstTie));

        List<TaskItemResponse> result = catalogService.listTasks(12L);

        assertThat(result).extracting(TaskItemResponse::id).containsExactly(100L, 101L, 102L);
        assertThat(result.get(0).categoryId()).isEqualTo(12L);
        assertThat(result.get(0).imageUrl()).isNull();
        assertThat(result.get(0).displayOrder()).isZero();
        assertThat(result.get(1).imageUrl()).isEqualTo("/api/v1/catalog-media/tasks/101/image?v=abc123");
        assertThat(result.get(1).displayOrder()).isEqualTo(1);
    }

    @Test
    void listTasksReturnsEmptyListWhenParentCategoryHasNoActiveTasks() {
        CategoryItemResponse parent = new CategoryItemResponse(
                1L, "Cleaning", "Home cleaning", true,
                new BigDecimal("299.00"), new BigDecimal("1.00")
        );
        when(catalogRepository.findCategoryById(1L)).thenReturn(Optional.of(parent));
        when(catalogRepository.listTasksForCategory(1L)).thenReturn(List.of());

        List<TaskItemResponse> result = catalogService.listTasks(1L);

        assertThat(result).isEmpty();
    }

    @Test
    void listTasksRejectsInvalidCategoryId() {
        assertThatThrownBy(() -> catalogService.listTasks(0L))
                .isInstanceOf(ApiException.class)
                .satisfies(e -> assertThat(((ApiException) e).getStatus()).isEqualTo(HttpStatus.BAD_REQUEST));
    }

    @Test
    void listTasksRejectsUnknownCategory() {
        when(catalogRepository.findCategoryById(99L)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> catalogService.listTasks(99L))
                .isInstanceOf(ApiException.class)
                .satisfies(e -> assertThat(((ApiException) e).getStatus()).isEqualTo(HttpStatus.NOT_FOUND));
    }

    @Test
    void validateLocationReturnsServiceableForIndiaCoordinates() {
        LocationValidationRequest request = new LocationValidationRequest(
                new BigDecimal("12.9716"),
                new BigDecimal("77.5946"),
                "MG Road, Bengaluru",
                "560001"
        );

        LocationValidationResponse response = locationService.validateLocation(request);

        assertThat(response.serviceable()).isTrue();
        assertThat(response.zone()).isEqualTo("ZONE_METRO_DEFAULT");
    }

    @Test
    void validateLocationReturnsOutOfCoverageForForeignCoordinates() {
        LocationValidationRequest request = new LocationValidationRequest(
                new BigDecimal("51.5074"), // London latitude
                new BigDecimal("-0.1278"),
                "Trafalgar Square",
                "WC2N"
        );

        LocationValidationResponse response = locationService.validateLocation(request);

        assertThat(response.serviceable()).isFalse();
        assertThat(response.zone()).isEqualTo("OUT_OF_COVERAGE");
    }
}
