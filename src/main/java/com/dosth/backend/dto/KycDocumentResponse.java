package com.dosth.backend.dto;
import com.dosth.backend.entity.*;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;
import java.time.OffsetDateTime;
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record KycDocumentResponse(long documentId,KycDocumentType documentType,int revision,KycDocumentStatus status,
        String rejectionReason,String mediaType,long sizeBytes,OffsetDateTime uploadedAt,
        Long reviewerUserId,OffsetDateTime reviewedAt,long applicationVersion){
    @Override public String toString(){return "KycDocumentResponse[REDACTED]";}
}
