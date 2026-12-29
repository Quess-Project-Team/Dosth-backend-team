package com.dosth.backend.Controller;

import com.dosth.backend.common.exception.ApiException;
import com.dosth.backend.dto.CustomerEligibleHelperDtos.EligibleHelper;
import com.dosth.backend.dto.CustomerMobileDtos.CustomerPageResponse;
import com.dosth.backend.service.CustomerEligibleHelpersService;
import java.math.BigDecimal;
import java.time.Instant;
import org.springframework.http.CacheControl;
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
@RequestMapping("/api/v1/customers/me/eligible-helpers")
public class CustomerEligibleHelpersController {
    private final CustomerEligibleHelpersService service;

    public CustomerEligibleHelpersController(CustomerEligibleHelpersService service) {
        this.service = service;
    }

    @GetMapping
    public ResponseEntity<CustomerPageResponse<EligibleHelper>> list(
            @AuthenticationPrincipal Jwt customer,
            Authentication authentication,
            @RequestParam long categoryId,
            @RequestParam long taskId,
            @RequestParam BigDecimal latitude,
            @RequestParam BigDecimal longitude,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size,
            @RequestParam(required = false) String bookingMode,
            @RequestParam(required = false) Instant scheduledAt,
            @RequestParam(required = false) BigDecimal durationHours) {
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
        boolean scheduledParamsPresent = (bookingMode != null && !bookingMode.isBlank())
                || scheduledAt != null || durationHours != null;
        CustomerPageResponse<EligibleHelper> result = scheduledParamsPresent
                ? service.list(customerId, categoryId, taskId, latitude, longitude, page, size,
                        bookingMode, scheduledAt, durationHours)
                : service.list(customerId, categoryId, taskId, latitude, longitude, page, size);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(result);
    }
}
