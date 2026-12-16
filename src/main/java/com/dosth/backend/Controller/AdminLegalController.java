package com.dosth.backend.Controller;

import com.dosth.backend.common.exception.ApiException;
import com.dosth.backend.dto.AdminLegalDocumentResponse;
import com.dosth.backend.dto.AdminLegalDocumentsResponse;
import com.dosth.backend.dto.AdminUpdateLegalDocumentRequest;
import com.dosth.backend.service.LegalDocumentService;
import jakarta.validation.Valid;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@Validated
@RestController
@RequestMapping("/api/v1/admin/legal")
public class AdminLegalController {

    private final LegalDocumentService legalDocumentService;

    public AdminLegalController(LegalDocumentService legalDocumentService) {
        this.legalDocumentService = legalDocumentService;
    }

    @GetMapping
    public ResponseEntity<AdminLegalDocumentsResponse> listDocuments() {
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(legalDocumentService.listAdminDocuments());
    }

    @PutMapping("/{audience}/{type}")
    public ResponseEntity<AdminLegalDocumentResponse> updateDocument(
            @AuthenticationPrincipal Jwt jwt,
            @PathVariable("audience") String audience,
            @PathVariable("type") String type,
            @Valid @RequestBody AdminUpdateLegalDocumentRequest request
    ) {
        Long adminId = adminId(jwt);
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(legalDocumentService.updateDocument(adminId, audience, type, request));
    }

    private Long adminId(Jwt jwt) {
        if (jwt == null || jwt.getSubject() == null || jwt.getSubject().isBlank()) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "ACCOUNT_INACTIVE", "Admin account is not active");
        }
        try {
            return Long.valueOf(jwt.getSubject().trim());
        } catch (NumberFormatException ex) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "ACCOUNT_INACTIVE", "Admin account is not active");
        }
    }
}
