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
