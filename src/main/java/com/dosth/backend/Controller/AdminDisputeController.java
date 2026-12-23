package com.dosth.backend.Controller;

import com.dosth.backend.dto.AdminDisputeDetailResponse;
import com.dosth.backend.dto.AdminDisputePageResponse;
import com.dosth.backend.dto.AdminUpdateDisputeRequest;
import com.dosth.backend.dto.AdminUpdateDisputeResponse;
import com.dosth.backend.service.AdminDisputeService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import java.time.LocalDate;
import java.util.List;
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
@RequestMapping("/api/v1/admin/disputes")
public class AdminDisputeController {

    private final AdminDisputeService adminDisputeService;

    public AdminDisputeController(AdminDisputeService adminDisputeService) {
        this.adminDisputeService = adminDisputeService;
    }

    @GetMapping
    public ResponseEntity<AdminDisputePageResponse> listDisputes(
            @RequestParam(defaultValue = "0") @Min(0) int page,
            @RequestParam(defaultValue = "20") @Min(1) @Max(100) int size,
            @RequestParam(required = false) List<String> status,
            @RequestParam(required = false) String raisedByRole,
            @RequestParam(required = false) String category,
            @RequestParam(required = false) Long bookingId,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate createdFrom,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate createdTo,
            @RequestParam(required = false, defaultValue = "createdAt") String sortBy,
            @RequestParam(required = false, defaultValue = "DESC") String direction
    ) {
        return ResponseEntity.ok(adminDisputeService.listDisputes(
                page, size, status, raisedByRole, category, bookingId, createdFrom, createdTo, sortBy, direction
        ));
    }

    @GetMapping("/{id}")
    public ResponseEntity<AdminDisputeDetailResponse> getDispute(@PathVariable("id") Long id) {
        return ResponseEntity.ok(adminDisputeService.getDisputeDetail(id));
    }

    @PatchMapping("/{id}")
    public ResponseEntity<AdminUpdateDisputeResponse> updateDispute(
            @AuthenticationPrincipal Jwt jwt,
            @PathVariable("id") Long id,
            @Valid @RequestBody AdminUpdateDisputeRequest request
    ) {
        Long adminId = Long.valueOf(jwt.getSubject());
        return ResponseEntity.ok(adminDisputeService.updateDispute(adminId, id, request));
    }
}
