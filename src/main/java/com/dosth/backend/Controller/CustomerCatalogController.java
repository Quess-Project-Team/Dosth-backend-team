package com.dosth.backend.Controller;

import com.dosth.backend.dto.CustomerMobileDtos.CategoryFormConfigResponse;
import com.dosth.backend.dto.CustomerMobileDtos.CategoryItemResponse;
import com.dosth.backend.dto.CustomerMobileDtos.TaskItemResponse;
import com.dosth.backend.service.CustomerCatalogService;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
@RequestMapping("/api/v1/categories")
public class CustomerCatalogController {

    private final CustomerCatalogService catalogService;

    public CustomerCatalogController(CustomerCatalogService catalogService) {
        this.catalogService = catalogService;
    }

    @GetMapping
    public ResponseEntity<List<CategoryItemResponse>> listCategories() {
        return ResponseEntity.ok(catalogService.listCategories());
    }

    @GetMapping("/{id}/tasks")
    public ResponseEntity<List<TaskItemResponse>> listTasks(@PathVariable Long id,
            @RequestParam(required = false) Long helperId) {
        return ResponseEntity.ok(catalogService.listTasks(id, helperId));
    }

    @GetMapping("/{id}/form-config")
    public ResponseEntity<CategoryFormConfigResponse> getFormConfig(@PathVariable Long id) {
        return ResponseEntity.ok(catalogService.getFormConfig(id));
    }
}
