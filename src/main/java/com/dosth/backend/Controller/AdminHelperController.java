package com.dosth.backend.Controller;

import com.dosth.backend.dto.HelperDirectoryItemResponse;
import com.dosth.backend.dto.HelperDirectoryResponse;
import com.dosth.backend.service.HelperDirectoryService;
import com.dosth.backend.service.HelperManagementService;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/v1/admin/helpers")
public class AdminHelperController {

    private final HelperDirectoryService helperDirectoryService;
    private final HelperManagementService managementService;

    public AdminHelperController(HelperDirectoryService helperDirectoryService,
            HelperManagementService managementService) {
        this.helperDirectoryService = helperDirectoryService;
        this.managementService = managementService;
    }

    @GetMapping
    public ResponseEntity<HelperDirectoryResponse> listHelpers(@AuthenticationPrincipal Jwt jwt) {
        managementService.requireActiveAdmin(jwt == null ? null : jwt.getSubject());
        return ResponseEntity.ok(helperDirectoryService.listHelpers());
    }

    @GetMapping("/{id}")
    public ResponseEntity<HelperDirectoryItemResponse> getHelper(@PathVariable String id,
            @AuthenticationPrincipal Jwt jwt) {
        managementService.requireActiveAdmin(jwt == null ? null : jwt.getSubject());
        return ResponseEntity.ok(helperDirectoryService.getHelper(parseHelperId(id)));
    }

    @DeleteMapping("/{id}")
    public ResponseEntity<Void> deactivateHelper(@PathVariable String id,
            @AuthenticationPrincipal Jwt jwt) {
        managementService.deactivateHelper(parseHelperId(id),
                jwt == null ? null : jwt.getSubject());
        return ResponseEntity.noContent().build();
    }

    @PatchMapping("/{id}/reactivate")
    public ResponseEntity<HelperDirectoryItemResponse> reactivateHelper(@PathVariable String id,
            @AuthenticationPrincipal Jwt jwt) {
        return ResponseEntity.ok(managementService.reactivateHelper(parseHelperId(id),
                jwt == null ? null : jwt.getSubject()));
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
