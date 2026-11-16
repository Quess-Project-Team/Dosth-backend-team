package com.dosth.backend.dto;
import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.databind.JsonNode;
import com.dosth.backend.common.exception.KycException;
import java.util.*;
public record KycDraftPatchRequest(long expectedVersion,Map<String,String> fields){
    public static final Set<String> PERSONAL=Set.of("full_legal_name","date_of_birth","address_line1","address_line2","city","state","pin_code");
    @JsonCreator(mode=JsonCreator.Mode.DELEGATING)
    public static KycDraftPatchRequest parse(JsonNode body){
        var allowed=new HashSet<>(PERSONAL);allowed.add("expected_version");KycRequestParser.fields(body,allowed);
        long version=KycRequestParser.number(body,"expected_version",false);
        Map<String,String> values=new LinkedHashMap<>();
        for(String field:PERSONAL)if(body.has(field))values.put(field,KycRequestParser.text(body,field));
        if(values.isEmpty())throw KycException.invalid(Map.of("body","At least one personal field is required"));
        return new KycDraftPatchRequest(version,Collections.unmodifiableMap(values));
    }
    @Override public String toString(){return "KycDraftPatchRequest[REDACTED]";}
}
