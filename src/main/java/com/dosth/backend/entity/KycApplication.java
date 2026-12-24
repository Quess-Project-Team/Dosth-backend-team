package com.dosth.backend.entity;
import java.time.LocalDate;
import java.time.OffsetDateTime;
/** Private persistence model, mapped with parameterized JDBC like HelperManagementRepository. */
public record KycApplication(long helperId, String fullLegalName, LocalDate dateOfBirth,
        String addressLine1, String addressLine2, String city, String state, String pinCode,
        KycApplicationStatus status, boolean profilePhotoRequired, long version, int submissionNumber, Long reviewerUserId,
        String reviewRemarks, OffsetDateTime submittedAt, OffsetDateTime reviewStartedAt,
        OffsetDateTime reviewedAt, OffsetDateTime createdAt, OffsetDateTime updatedAt) {
    @Override public String toString() { return "KycApplication[REDACTED]"; }
}
