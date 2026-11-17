package com.dosth.backend.dto;
import com.dosth.backend.entity.KycApplicationStatus;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;
import java.time.OffsetDateTime;
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record KycQueueItemResponse(long helperId,String fullLegalName,KycApplicationStatus status,
        long version,int submissionNumber,OffsetDateTime submittedAt,Long reviewerUserId){
    @Override public String toString(){return "KycQueueItemResponse[REDACTED]";}
}
