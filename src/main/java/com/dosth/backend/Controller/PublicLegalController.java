package com.dosth.backend.Controller;

import com.dosth.backend.dto.LegalDocumentPublicResponse;
import com.dosth.backend.dto.LegalVersionsResponse;
import com.dosth.backend.service.LegalDocumentService;
import com.dosth.backend.service.LegalDocumentService.PublicDocumentResult;
import com.dosth.backend.service.LegalDocumentService.PublicVersionsResult;
import java.util.concurrent.TimeUnit;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/public/legal")
public class PublicLegalController {

    private static final CacheControl DOCUMENT_CACHE =
            CacheControl.maxAge(300, TimeUnit.SECONDS).cachePublic();
    private static final CacheControl VERSIONS_CACHE =
            CacheControl.maxAge(60, TimeUnit.SECONDS).cachePublic();

    private final LegalDocumentService legalDocumentService;

    public PublicLegalController(LegalDocumentService legalDocumentService) {
        this.legalDocumentService = legalDocumentService;
    }

    @GetMapping("/versions")
    public ResponseEntity<LegalVersionsResponse> getVersions(
            @RequestHeader(value = HttpHeaders.IF_NONE_MATCH, required = false) String ifNoneMatch
    ) {
        PublicVersionsResult result = legalDocumentService.getPublicVersions();
        if (legalDocumentService.matchesIfNoneMatch(ifNoneMatch, result.eTag())) {
            return ResponseEntity.status(HttpStatus.NOT_MODIFIED)
                    .eTag(result.eTag())
                    .cacheControl(VERSIONS_CACHE)
                    .build();
        }
        return ResponseEntity.ok()
                .eTag(result.eTag())
                .cacheControl(VERSIONS_CACHE)
                .body(result.response());
    }

    @GetMapping("/{audience}/{type}")
    public ResponseEntity<LegalDocumentPublicResponse> getDocument(
            @PathVariable("audience") String audience,
            @PathVariable("type") String type,
            @RequestHeader(value = HttpHeaders.IF_NONE_MATCH, required = false) String ifNoneMatch
    ) {
        PublicDocumentResult result = legalDocumentService.getPublicDocument(audience, type);
        if (legalDocumentService.matchesIfNoneMatch(ifNoneMatch, result.eTag())) {
            return ResponseEntity.status(HttpStatus.NOT_MODIFIED)
                    .eTag(result.eTag())
                    .cacheControl(DOCUMENT_CACHE)
                    .build();
        }
        return ResponseEntity.ok()
                .eTag(result.eTag())
                .cacheControl(DOCUMENT_CACHE)
                .body(result.response());
    }
}
