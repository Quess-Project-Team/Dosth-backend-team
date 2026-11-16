package com.dosth.backend.dto;
import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.databind.JsonNode;
import java.util.Set;
public record KycReviewRequest(long expectedVersion,int submissionNumber){
    @JsonCreator(mode=JsonCreator.Mode.DELEGATING) public static KycReviewRequest parse(JsonNode body){
        KycRequestParser.fields(body,Set.of("expected_version","submission_number"));
        long number=KycRequestParser.number(body,"submission_number",true);
        if(number>Integer.MAX_VALUE)throw com.dosth.backend.common.exception.KycException.conflict();
        return new KycReviewRequest(KycRequestParser.number(body,"expected_version",false),(int)number);
    }
}
