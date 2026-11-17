package com.dosth.backend.dto;
import com.dosth.backend.common.exception.KycException;
import com.fasterxml.jackson.databind.JsonNode;
import java.util.*;
public final class KycRequestParser {
    private KycRequestParser(){}
    public static void fields(JsonNode body,Set<String> allowed){
        if(body==null||!body.isObject())throw KycException.invalid(Map.of("body","A JSON object is required"));
        body.fieldNames().forEachRemaining(k->{if(!allowed.contains(k))throw KycException.invalid(Map.of("body","Unknown or protected property"));});
    }
    public static long number(JsonNode body,String field,boolean positive){
        JsonNode n=body.get(field);
        if(n==null||!n.isIntegralNumber()||!n.canConvertToLong()||n.longValue()<(positive?1:0))
            throw KycException.invalid(Map.of(field,"A valid "+(positive?"positive":"nonnegative")+" integer is required"));
        return n.longValue();
    }
    public static String text(JsonNode body,String field){
        JsonNode n=body.get(field);if(n==null||n.isNull())return null;
        if(!n.isTextual())throw KycException.invalid(Map.of(field,"A string is required"));
        return n.textValue().trim();
    }
}
