package com.dosth.backend.service;

import com.dosth.backend.common.exception.ApiException;
import com.dosth.backend.dto.AdminLegalDocumentResponse;
import com.dosth.backend.dto.AdminLegalDocumentsResponse;
import com.dosth.backend.dto.AdminUpdateLegalDocumentRequest;
import com.dosth.backend.dto.ApiFieldError;
import com.dosth.backend.dto.LegalDocumentPublicResponse;
import com.dosth.backend.dto.LegalDocumentVersionSummary;
import com.dosth.backend.dto.LegalVersionsResponse;
import com.dosth.backend.repository.LegalDocumentRepository;
import com.dosth.backend.repository.LegalDocumentRepository.LegalDocumentRow;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Collectors;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class LegalDocumentService {

    public static final int MAX_CONTENT_LENGTH = 100_000;

    private final LegalDocumentRepository legalDocumentRepository;
    private final AdminAuditLogService auditLogService;

    public LegalDocumentService(
            LegalDocumentRepository legalDocumentRepository,
            AdminAuditLogService auditLogService
    ) {
        this.legalDocumentRepository = legalDocumentRepository;
        this.auditLogService = auditLogService;
    }

    @Transactional(readOnly = true)
    public PublicDocumentResult getPublicDocument(String rawAudience, String rawType) {
        String audienceDb = parseAudience(rawAudience);
        String docTypeDb = parseDocType(rawType);

        LegalDocumentRow row = legalDocumentRepository.findByAudienceAndDocType(audienceDb, docTypeDb)
                .orElseThrow(() -> new ApiException(
                        HttpStatus.NOT_FOUND,
                        "LEGAL_CONTENT_NOT_PUBLISHED",
                        "Legal document has not been published yet"
                ));

        if (row.version() <= 0) {
            throw new ApiException(
                    HttpStatus.NOT_FOUND,
                    "LEGAL_CONTENT_NOT_PUBLISHED",
                    "Legal document has not been published yet"
            );
        }

        String audienceLower = row.audience().toLowerCase(Locale.ROOT);
        String typeLower = row.docType().toLowerCase(Locale.ROOT);
        String eTag = "\"legal-" + audienceLower + "-" + typeLower + "-v" + row.version() + "\"";

        LegalDocumentPublicResponse payload = new LegalDocumentPublicResponse(
                audienceLower,
                typeLower,
                titleFor(row.docType()),
                row.content(),
                row.version(),
                row.updatedAt()
        );
        return new PublicDocumentResult(payload, eTag);
    }

    @Transactional(readOnly = true)
    public PublicVersionsResult getPublicVersions() {
        List<LegalDocumentVersionSummary> summaries = legalDocumentRepository.findAllOrdered().stream()
                .map(row -> new LegalDocumentVersionSummary(
                        row.audience().toLowerCase(Locale.ROOT),
                        row.docType().toLowerCase(Locale.ROOT),
                        row.version(),
                        row.updatedAt()
                ))
                .toList();

        String versionTuple = summaries.stream()
                .map(item -> item.audience() + "-" + item.type() + "-v" + item.version())
                .collect(Collectors.joining("_"));
        String eTag = "\"legal-versions-" + versionTuple + "\"";

        return new PublicVersionsResult(new LegalVersionsResponse(summaries), eTag);
    }

    @Transactional(readOnly = true)
    public AdminLegalDocumentsResponse listAdminDocuments() {
        List<AdminLegalDocumentResponse> documents = legalDocumentRepository.findAllOrdered().stream()
                .map(this::toAdminResponse)
                .toList();
        return new AdminLegalDocumentsResponse(documents);
    }

    @Transactional
    public AdminLegalDocumentResponse updateDocument(
            Long adminUserId,
            String rawAudience,
            String rawType,
            AdminUpdateLegalDocumentRequest request
    ) {
        String audienceDb = parseAudience(rawAudience);
        String docTypeDb = parseDocType(rawType);
        String normalizedContent = normalizeAndValidateContent(request != null ? request.content() : null);

        if (request == null || request.expectedVersion() == null || request.expectedVersion() < 0) {
            throw new ApiException(
                    HttpStatus.BAD_REQUEST,
                    "VALIDATION_ERROR",
                    "Request validation failed",
                    List.of(new ApiFieldError("expectedVersion", "expectedVersion must be greater than or equal to 0"))
            );
        }

        LegalDocumentRow updated = legalDocumentRepository.updateIfVersionMatches(
                audienceDb,
                docTypeDb,
                normalizedContent,
                request.expectedVersion(),
                adminUserId
        ).orElseThrow(() -> new ApiException(
                HttpStatus.CONFLICT,
                "LEGAL_VERSION_CONFLICT",
                "This text was updated by another admin. Reload and try again."
        ));

        auditLogService.logAction(
                adminUserId,
                "LEGAL_DOCUMENT_UPDATED",
                "legal_documents",
                updated.id(),
                Map.of(
                        "audience", updated.audience().toLowerCase(Locale.ROOT),
                        "type", updated.docType().toLowerCase(Locale.ROOT),
                        "version", updated.version()
                )
        );

        return toAdminResponse(updated);
    }

    public boolean matchesIfNoneMatch(String ifNoneMatchHeader, String strongETag) {
        if (ifNoneMatchHeader == null || ifNoneMatchHeader.isBlank() || strongETag == null) {
            return false;
        }
        for (String candidate : ifNoneMatchHeader.split(",")) {
            String trimmed = candidate.trim();
            if ("*".equals(trimmed)) {
                return true;
            }
            if (trimmed.startsWith("W/")) {
                trimmed = trimmed.substring(2).trim();
            }
            if (strongETag.equals(trimmed)) {
                return true;
            }
        }
        return false;
    }

    private AdminLegalDocumentResponse toAdminResponse(LegalDocumentRow row) {
        return new AdminLegalDocumentResponse(
                row.audience().toLowerCase(Locale.ROOT),
                row.docType().toLowerCase(Locale.ROOT),
                row.content(),
                row.version(),
                row.updatedAt(),
                row.updatedBy()
        );
    }

    private String parseAudience(String rawAudience) {
        if (rawAudience == null || rawAudience.isBlank()) {
            throw invalidParameter("Invalid audience. Allowed values: customer, helper");
        }
        return switch (rawAudience.trim().toUpperCase(Locale.ROOT)) {
            case "CUSTOMER" -> "CUSTOMER";
            case "HELPER" -> "HELPER";
            default -> throw invalidParameter("Invalid audience. Allowed values: customer, helper");
        };
    }

    private String parseDocType(String rawType) {
        if (rawType == null || rawType.isBlank()) {
            throw invalidParameter("Invalid document type. Allowed values: terms, privacy");
        }
        return switch (rawType.trim().toUpperCase(Locale.ROOT)) {
            case "TERMS" -> "TERMS";
            case "PRIVACY" -> "PRIVACY";
            default -> throw invalidParameter("Invalid document type. Allowed values: terms, privacy");
        };
    }

    private String normalizeAndValidateContent(String rawContent) {
        if (rawContent == null) {
            throw contentValidationError("Content is required");
        }
        String normalized = rawContent.replace("\r\n", "\n").replace('\r', '\n').trim();
        if (normalized.isBlank()) {
            throw contentValidationError("Content is required");
        }
        if (normalized.length() > MAX_CONTENT_LENGTH) {
            throw contentValidationError("Content must not exceed " + MAX_CONTENT_LENGTH + " characters");
        }
        return normalized;
    }

    private String titleFor(String docTypeDb) {
        return "TERMS".equals(docTypeDb) ? "Terms and Conditions" : "Privacy Policy";
    }

    private ApiException invalidParameter(String message) {
        return new ApiException(HttpStatus.BAD_REQUEST, "INVALID_PARAMETER", message);
    }

    private ApiException contentValidationError(String message) {
        return new ApiException(
                HttpStatus.BAD_REQUEST,
                "VALIDATION_ERROR",
                "Request validation failed",
                List.of(new ApiFieldError("content", message))
        );
    }

    public record PublicDocumentResult(LegalDocumentPublicResponse response, String eTag) {
    }

    public record PublicVersionsResult(LegalVersionsResponse response, String eTag) {
    }
}
