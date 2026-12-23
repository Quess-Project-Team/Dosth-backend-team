package com.dosth.backend.service;

import com.dosth.backend.common.exception.ApiException;
import com.dosth.backend.dto.CustomerMobileDtos.CategoryFormConfigResponse;
import com.dosth.backend.dto.CustomerMobileDtos.CategoryItemResponse;
import com.dosth.backend.dto.CustomerMobileDtos.TaskItemResponse;
import com.dosth.backend.dynamic.DirectBookingFallbackPricing;
import com.dosth.backend.repository.CustomerCatalogRepository;
import org.springframework.beans.factory.annotation.Autowired;
import java.time.Instant;
import java.util.Comparator;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

@Service
public class CustomerCatalogService {

    private static final Comparator<CategoryItemResponse> CATEGORY_ORDER =
            Comparator.comparingInt(CategoryItemResponse::displayOrder)
                    .thenComparing(CategoryItemResponse::id, Comparator.nullsLast(Long::compareTo));

    private static final Comparator<TaskItemResponse> TASK_ORDER =
            Comparator.comparingInt(TaskItemResponse::displayOrder)
                    .thenComparing(TaskItemResponse::id, Comparator.nullsLast(Long::compareTo));

    private final CustomerCatalogRepository catalogRepository;
    private final HelperEligibilityService helperEligibility;
    private final DirectBookingFallbackPricing fallbackPricing;

    @Autowired
    public CustomerCatalogService(CustomerCatalogRepository catalogRepository,
            HelperEligibilityService helperEligibility,
            DirectBookingFallbackPricing fallbackPricing) {
        this.catalogRepository = catalogRepository;
        this.helperEligibility = helperEligibility;
        this.fallbackPricing = fallbackPricing;
    }

    public CustomerCatalogService(CustomerCatalogRepository catalogRepository, HelperEligibilityService helperEligibility) {
        this(catalogRepository, helperEligibility, null);
    }

    public CustomerCatalogService(CustomerCatalogRepository catalogRepository) {
        this(catalogRepository, null, null);
    }

    @Transactional(readOnly = true)
    public List<CategoryItemResponse> listCategories() {
        return catalogRepository.listActiveCategories().stream()
                .sorted(CATEGORY_ORDER)
                .toList();
    }

    @Transactional(readOnly = true)
    public List<TaskItemResponse> listTasks(Long categoryId) {
        return listTasks(categoryId, null);
    }

    @Transactional(readOnly = true)
    public List<TaskItemResponse> listTasks(Long categoryId, Long helperId) {
        if (categoryId == null || categoryId <= 0) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_CATEGORY", "A valid category ID is required");
        }

        catalogRepository.findCategoryById(categoryId)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "CATEGORY_NOT_FOUND", "Category not found"));

        if (helperId == null) return catalogRepository.listTasksForCategory(categoryId).stream()
                .sorted(TASK_ORDER)
                .toList();
        if (helperId <= 0) throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_HELPER", "A valid helper ID is required");
        if (helperEligibility == null) throw new IllegalStateException("Helper eligibility service is not configured");
        var state = helperEligibility.check(helperId);
        if (!state.eligible()) throw new ApiException(HttpStatus.CONFLICT, "HELPER_NOT_ELIGIBLE",
                "The helper does not meet current account and KYC requirements");
        Instant now = Instant.now();
        return catalogRepository.listEligibleTasksForHelper(categoryId, helperId).stream()
                .filter(task -> fallbackPricing == null
                        || fallbackPricing.isDirectBookingAvailable(categoryId, task.id(), now))
                .sorted(TASK_ORDER)
                .toList();
    }

    @Transactional(readOnly = true)
    public CategoryFormConfigResponse getFormConfig(Long categoryId) {
        if (categoryId == null || categoryId <= 0) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_CATEGORY", "A valid category ID is required");
        }

        return catalogRepository.getCategoryFormConfig(categoryId)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "CATEGORY_NOT_FOUND", "Category not found or inactive"));
    }
}
