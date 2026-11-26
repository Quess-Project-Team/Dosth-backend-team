package com.dosth.backend.Controller;

import com.dosth.backend.dto.CustomerMobileDtos.CustomerPageResponse;
import com.dosth.backend.dto.CustomerMobileDtos.HelperReviewResponse;
import com.dosth.backend.dto.CustomerMobileDtos.PublicHelperResponse;
import com.dosth.backend.service.CustomerHelperDiscoveryService;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
@RequestMapping("/api/v1/helpers")
public class CustomerHelperDiscoveryController {

    private final CustomerHelperDiscoveryService discoveryService;

    public CustomerHelperDiscoveryController(CustomerHelperDiscoveryService discoveryService) {
        this.discoveryService = discoveryService;
    }

    @GetMapping
    public ResponseEntity<CustomerPageResponse<PublicHelperResponse>> discoverHelpers(
            @RequestParam(required = false) Long categoryId,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size
    ) {
        return ResponseEntity.ok(discoveryService.discoverHelpers(categoryId, page, size));
    }

    @GetMapping("/{id:\\d+}")
    public ResponseEntity<PublicHelperResponse> getHelperProfile(@PathVariable Long id) {
        return ResponseEntity.ok(discoveryService.getHelperProfile(id));
    }

    @GetMapping("/{id:\\d+}/reviews")
    public ResponseEntity<List<HelperReviewResponse>> getHelperReviews(@PathVariable Long id) {
        return ResponseEntity.ok(discoveryService.getHelperReviews(id));
    }
}
