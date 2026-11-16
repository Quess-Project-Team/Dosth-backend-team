package com.dosth.backend.dto;
import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.databind.JsonNode;
import com.dosth.backend.common.exception.KycException;
import java.util.*;
public record KycCategorySelectionRequest(long expectedVersion,List<Long> categoryIds){
    @JsonCreator(mode=JsonCreator.Mode.DELEGATING)
    public static KycCategorySelectionRequest parse(JsonNode body){
        KycRequestParser.fields(body,Set.of("expected_version","category_ids"));
        long version=KycRequestParser.number(body,"expected_version",false);
        JsonNode array=body.get("category_ids");
        if(array==null||!array.isArray()||array.size()>100)throw KycException.invalid(Map.of("category_ids","An array of up to 100 category IDs is required"));
        List<Long> ids=new ArrayList<>();
        for(JsonNode n:array){
            if(!n.isIntegralNumber()||!n.canConvertToLong()||n.longValue()<=0)throw KycException.invalid(Map.of("category_ids","Positive category IDs are required"));
            ids.add(n.longValue());
        }
        if(new HashSet<>(ids).size()!=ids.size())throw KycException.invalid(Map.of("category_ids","Duplicate categories are not allowed"));
        return new KycCategorySelectionRequest(version,List.copyOf(ids));
    }
}
