package com.dosth.backend.Controller;

import com.dosth.backend.dto.AdminCustomerPageResponse;
import com.dosth.backend.dto.AdminCustomerResponse;
import com.dosth.backend.dto.AdminCustomerStatusRequest;
import com.dosth.backend.dto.AdminCustomerSummaryResponse;
import com.dosth.backend.dto.AdminCustomerUpdateRequest;
import com.dosth.backend.service.AdminCustomerService;
import java.time.LocalDate;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Size;

import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@Validated
@RestController
@RequestMapping("/api/v1/admin/customers")
public class AdminCustomerController {

    private final AdminCustomerService adminCustomerService;

    public AdminCustomerController(AdminCustomerService adminCustomerService) {
        this.adminCustomerService = adminCustomerService;
    }

    @GetMapping
    public AdminCustomerPageResponse listCustomers(
            @RequestParam(defaultValue = "0") @Min(0) int page,
            @RequestParam(defaultValue = "20") @Min(1) @Max(100) int size,
            @RequestParam(required = false) @Size(max = 100) String search,
            @RequestParam(required = false) @Size(max = 20) String status,
            @RequestParam(required = false)
            @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate registeredFrom,
            @RequestParam(required = false)
            @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate registeredTo,
            @RequestParam(defaultValue = "createdAt") String sortBy,
            @RequestParam(defaultValue = "DESC") String direction
    ) {
        return adminCustomerService.listCustomers(
                page,
                size,
                search,
                status,
                registeredFrom,
                registeredTo,
                sortBy,
                direction
        );
    }

    @GetMapping("/summary")
    public AdminCustomerSummaryResponse getCustomerSummary() {
        return adminCustomerService.getCustomerSummary();
    }

    @GetMapping("/{id}")
    public AdminCustomerResponse getCustomer(@PathVariable @Min(1) Long id) {
        return adminCustomerService.getCustomer(id);
    }

    @PatchMapping("/{id}")
    public AdminCustomerResponse updateCustomer(
            @PathVariable @Min(1) Long id,
            @Valid @RequestBody AdminCustomerUpdateRequest request,
            @AuthenticationPrincipal Jwt jwt
    ) {
        return adminCustomerService.updateCustomer(
                adminId(jwt),
                id,
                request
        );
    }

    @PatchMapping("/{id}/status")
    public AdminCustomerResponse updateCustomerStatus(
            @PathVariable @Min(1) Long id,
            @Valid @RequestBody AdminCustomerStatusRequest request,
            @AuthenticationPrincipal Jwt jwt
    ) {
        return adminCustomerService.updateCustomerStatus(
                adminId(jwt),
                id,
                request.status()
        );
    }

    @PatchMapping("/{id}/block")
    public AdminCustomerResponse blockCustomer(
            @PathVariable @Min(1) Long id,
            @AuthenticationPrincipal Jwt jwt
    ) {
        return adminCustomerService.blockCustomer(adminId(jwt), id);
    }

    @PatchMapping("/{id}/unblock")
    public AdminCustomerResponse unblockCustomer(
            @PathVariable @Min(1) Long id,
            @AuthenticationPrincipal Jwt jwt
    ) {
        return adminCustomerService.unblockCustomer(adminId(jwt), id);
    }

    private Long adminId(Jwt jwt) {
        if (jwt == null || jwt.getSubject() == null || jwt.getSubject().isBlank()) {
            throw new com.dosth.backend.common.exception.ApiException(
                    org.springframework.http.HttpStatus.UNAUTHORIZED,
                    "UNAUTHORIZED",
                    "Admin authentication required"
            );
        }
        try {
            long id = Long.parseLong(jwt.getSubject().trim());
            if (id <= 0) {
                throw new com.dosth.backend.common.exception.ApiException(
                        org.springframework.http.HttpStatus.UNAUTHORIZED,
                        "UNAUTHORIZED",
                        "Invalid admin subject"
                );
            }
            return id;
        } catch (NumberFormatException ex) {
            throw new com.dosth.backend.common.exception.ApiException(
                    org.springframework.http.HttpStatus.UNAUTHORIZED,
                    "UNAUTHORIZED",
                    "Invalid admin subject"
            );
        }
    }
}
