package com.dosth.backend.dto;
import java.util.List;
public record KycQueueResponse(List<KycQueueItemResponse> content,int page,int size,long totalElements){
    @Override public String toString(){return "KycQueueResponse[REDACTED]";}
}
