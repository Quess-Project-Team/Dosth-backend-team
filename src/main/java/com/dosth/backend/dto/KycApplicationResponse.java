package com.dosth.backend.dto;
import com.dosth.backend.entity.*;
import com.dosth.backend.repository.HelperCategoryRepository.Category;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;
import java.time.OffsetDateTime;
import java.util.*;
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record KycApplicationResponse(long helperId,String registeredMobile,boolean phoneVerificationEstablished,
        Map<String,Object> personalInformation,KycApplicationStatus status,long version,int submissionNumber,
        Long reviewerUserId,String reviewerRemarks,OffsetDateTime submittedAt,OffsetDateTime reviewedAt,
        List<Category> selectedCategories,List<KycDocumentResponse> documents,List<Map<String,Object>> reviewHistory){
    @Override public String toString(){return "KycApplicationResponse[REDACTED]";}
}
