package com.dosth.backend.helpers;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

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

    @GetMapping("/{id}")
    public ResponseEntity<HelperDirectoryItemResponse> getHelper(@PathVariable String id) {
        return ResponseEntity.ok(helperDirectoryService.getHelper(parseHelperId(id)));
    }

    private Long parseHelperId(String rawId) {
        try {
            long id = Long.parseLong(rawId);
            if (id > 0) {
                return id;
            }
        } catch (NumberFormatException ignored) {
            // The same client error covers non-numeric and out-of-range IDs.
        }
        throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                "Helper ID must be a positive integer");
    }
}
