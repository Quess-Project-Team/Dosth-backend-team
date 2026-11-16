package com.dosth.backend.dto;
import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.databind.JsonNode;
import java.util.Set;
public record KycVersionRequest(long expectedVersion){
    @JsonCreator(mode=JsonCreator.Mode.DELEGATING) public static KycVersionRequest parse(JsonNode body){
        KycRequestParser.fields(body,Set.of("expected_version"));
        return new KycVersionRequest(KycRequestParser.number(body,"expected_version",false));
    }
}
