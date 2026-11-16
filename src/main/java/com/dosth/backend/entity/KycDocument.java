package com.dosth.backend.entity;
import java.time.OffsetDateTime;
/** Contains a private storage key; never serialize this persistence model. */
public record KycDocument(long id, long helperId, KycDocumentType documentType, String objectKey,
        String originalFilename, String mediaType, long sizeBytes, String sha256, int revision,
        boolean current, KycDocumentStatus status, String reviewReason, Long reviewedBy,
        OffsetDateTime uploadedAt, OffsetDateTime reviewedAt, OffsetDateTime deletedAt,
        OffsetDateTime filePurgedAt) {
    @Override public String toString() { return "KycDocument[REDACTED]"; }
}
