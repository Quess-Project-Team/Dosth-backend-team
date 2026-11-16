package com.dosth.backend.dto;
import java.util.*;
public record KycHistoryResponse(List<Map<String,Object>> events,List<Map<String,Object>> submissions){
    @Override public String toString(){return "KycHistoryResponse[REDACTED]";}
}
