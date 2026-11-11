package com.dosth.backend.helpers;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/admin/helpers")
public class AdminHelperController {

    private final HelperDirectoryService helperDirectoryService;

    public AdminHelperController(HelperDirectoryService helperDirectoryService) {
        this.helperDirectoryService = helperDirectoryService;
    }

    @GetMapping
    public ResponseEntity<HelperDirectoryResponse> listHelpers() {
        return ResponseEntity.ok(helperDirectoryService.listHelpers());
    }
}
