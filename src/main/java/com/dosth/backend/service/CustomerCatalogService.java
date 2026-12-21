package com.dosth.backend.service;

import com.dosth.backend.common.exception.ApiException;
import com.dosth.backend.dto.CustomerMobileDtos.CategoryFormConfigResponse;
import com.dosth.backend.dto.CustomerMobileDtos.CategoryItemResponse;
import com.dosth.backend.dto.CustomerMobileDtos.TaskItemResponse;
import com.dosth.backend.repository.CustomerCatalogRepository;
import org.springframework.beans.factory.annotation.Autowired;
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

    @Autowired
    public CustomerCatalogService(CustomerCatalogRepository catalogRepository, HelperEligibilityService helperEligibility) {
        this.catalogRepository = catalogRepository; this.helperEligibility = helperEligibility;
    }

    public CustomerCatalogService(CustomerCatalogRepository catalogRepository) {
        this(catalogRepository, null);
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
        return catalogRepository.listEligibleTasksForHelper(categoryId, helperId).stream()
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
