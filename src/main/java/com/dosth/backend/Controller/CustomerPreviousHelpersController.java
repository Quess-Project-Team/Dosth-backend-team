package com.dosth.backend.Controller;

import com.dosth.backend.common.exception.ApiException;
import com.dosth.backend.dto.CustomerMobileDtos.CustomerPageResponse;
import com.dosth.backend.dto.CustomerPreviousHelperDtos.PreviousHelperResponse;
import com.dosth.backend.dto.CustomerPreviousHelperDtos.RebookEligibilityResponse;
import com.dosth.backend.service.CustomerPreviousHelpersService;
import com.dosth.backend.service.CustomerRebookEligibilityService;
import java.math.BigDecimal;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/customers/me")
public class CustomerPreviousHelpersController {
    private final CustomerPreviousHelpersService service;
    private final CustomerRebookEligibilityService rebookEligibilityService;

    public CustomerPreviousHelpersController(CustomerPreviousHelpersService service) {
        this(service, null);
    }

    @Autowired
    public CustomerPreviousHelpersController(CustomerPreviousHelpersService service,
            CustomerRebookEligibilityService rebookEligibilityService) {
        this.service = service;
        this.rebookEligibilityService = rebookEligibilityService;
    }

    @GetMapping("/recent-helpers")
    public ResponseEntity<CustomerPageResponse<PreviousHelperResponse>> recentHelpers(
            @AuthenticationPrincipal Jwt customer,
            Authentication authentication,
            @RequestParam(defaultValue = "RECENT") String filter,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size) {
        long customerId = requireCustomerId(customer, authentication);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(service.list(customerId, filter, page, size));
    }

    @GetMapping("/helpers/{helperId}/rebook-eligibility")
    public ResponseEntity<RebookEligibilityResponse> rebookEligibility(
            @AuthenticationPrincipal Jwt customer,
            Authentication authentication,
            @PathVariable long helperId,
            @RequestParam(required = false) BigDecimal latitude,
            @RequestParam(required = false) BigDecimal longitude) {
        long customerId = requireCustomerId(customer, authentication);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(rebookEligibilityService.check(customerId, helperId, latitude, longitude));
    }

    private static long requireCustomerId(Jwt customer, Authentication authentication) {
        if (authentication == null || authentication.getAuthorities().stream()
                .noneMatch(authority -> authority.getAuthority().equals("ROLE_CUSTOMER"))) {
            throw new ApiException(HttpStatus.FORBIDDEN, "CUSTOMER_REQUIRED", "Customer role required");
        }
        if (customer == null || customer.getSubject() == null) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "UNAUTHORIZED", "Customer authentication required");
        }
        try {
            return Long.parseLong(customer.getSubject());
        } catch (NumberFormatException e) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "UNAUTHORIZED", "Invalid customer identity");
        }
    }
}
