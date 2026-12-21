package com.dosth.backend.Controller;

import com.dosth.backend.common.exception.ApiException;
import com.dosth.backend.dto.CustomerMobileDtos.CustomerPageResponse;
import com.dosth.backend.dto.CustomerPreviousHelperDtos.PreviousHelperResponse;
import com.dosth.backend.service.CustomerPreviousHelpersService;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/customers/me")
public class CustomerPreviousHelpersController {
    private final CustomerPreviousHelpersService service;

    public CustomerPreviousHelpersController(CustomerPreviousHelpersService service) {
        this.service = service;
    }

    @GetMapping("/recent-helpers")
    public ResponseEntity<CustomerPageResponse<PreviousHelperResponse>> recentHelpers(
            @AuthenticationPrincipal Jwt customer,
            Authentication authentication,
            @RequestParam(defaultValue = "RECENT") String filter,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size) {
        if (authentication == null || authentication.getAuthorities().stream()
                .noneMatch(authority -> authority.getAuthority().equals("ROLE_CUSTOMER"))) {
            throw new ApiException(HttpStatus.FORBIDDEN, "CUSTOMER_REQUIRED", "Customer role required");
        }
        if (customer == null || customer.getSubject() == null) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "UNAUTHORIZED", "Customer authentication required");
        }
        long customerId;
        try {
            customerId = Long.parseLong(customer.getSubject());
        } catch (NumberFormatException e) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "UNAUTHORIZED", "Invalid customer identity");
        }
        return ResponseEntity.ok().cacheControl(org.springframework.http.CacheControl.noStore())
                .body(service.list(customerId, filter, page, size));
    }
}
