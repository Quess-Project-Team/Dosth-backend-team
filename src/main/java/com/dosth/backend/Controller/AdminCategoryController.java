package com.dosth.backend.Controller;

import com.dosth.backend.dto.AdminCategoryPageResponse;
import com.dosth.backend.dto.AdminCategoryResponse;
import com.dosth.backend.dto.AdminCreateCategoryRequest;
import com.dosth.backend.dto.AdminPublishRateRequest;
import com.dosth.backend.dto.AdminPublishRateResponse;
import com.dosth.backend.dto.AdminUpdateCategoryRequest;
import com.dosth.backend.dto.CategoryRateHistoryDto;
import com.dosth.backend.service.AdminCategoryService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@Validated
@RestController
@RequestMapping("/api/v1/admin/categories")
public class AdminCategoryController {

    private final AdminCategoryService adminCategoryService;

    public AdminCategoryController(AdminCategoryService adminCategoryService) {
        this.adminCategoryService = adminCategoryService;
    }

    @GetMapping
    public ResponseEntity<AdminCategoryPageResponse> listCategories(
            @RequestParam(defaultValue = "0") @Min(0) int page,
            @RequestParam(defaultValue = "20") @Min(1) @Max(100) int size,
            @RequestParam(required = false, defaultValue = "all") String active,
            @RequestParam(required = false) String q,
            @RequestParam(required = false, defaultValue = "displayOrder") String sortBy,
            @RequestParam(required = false, defaultValue = "ASC") String direction
    ) {
        return ResponseEntity.ok(adminCategoryService.listCategories(page, size, active, q, sortBy, direction));
    }

    @PostMapping
    public ResponseEntity<AdminCategoryResponse> createCategory(
            @AuthenticationPrincipal Jwt jwt,
            @Valid @RequestBody AdminCreateCategoryRequest request
    ) {
        Long adminId = Long.valueOf(jwt.getSubject());
        return ResponseEntity.status(HttpStatus.CREATED).body(adminCategoryService.createCategory(adminId, request));
    }

    @PatchMapping("/{id}")
    public ResponseEntity<AdminCategoryResponse> updateCategory(
            @AuthenticationPrincipal Jwt jwt,
            @PathVariable("id") Long id,
            @Valid @RequestBody AdminUpdateCategoryRequest request
    ) {
        Long adminId = Long.valueOf(jwt.getSubject());
        return ResponseEntity.ok(adminCategoryService.updateCategory(adminId, id, request));
    }

    @DeleteMapping("/{id}")
    public ResponseEntity<Void> deleteCategory(
            @AuthenticationPrincipal Jwt jwt,
            @PathVariable("id") Long id
    ) {
        Long adminId = Long.valueOf(jwt.getSubject());
        adminCategoryService.deleteCategory(adminId, id);
        return ResponseEntity.noContent().build();
    }

    @GetMapping("/{id}/rates")
    public ResponseEntity<List<CategoryRateHistoryDto>> getRates(@PathVariable("id") Long id) {
        return ResponseEntity.ok(adminCategoryService.getRateHistory(id));
    }

    @PostMapping("/{id}/rates")
    public ResponseEntity<AdminPublishRateResponse> publishRate(
            @AuthenticationPrincipal Jwt jwt,
            @PathVariable("id") Long id,
            @Valid @RequestBody AdminPublishRateRequest request
    ) {
        Long adminId = Long.valueOf(jwt.getSubject());
        return ResponseEntity.status(HttpStatus.CREATED).body(adminCategoryService.publishRate(adminId, id, request));
    }
}
