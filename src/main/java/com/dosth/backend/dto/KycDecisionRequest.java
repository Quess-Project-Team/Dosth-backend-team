package com.dosth.backend.dto;
import com.dosth.backend.common.exception.KycException;
import com.dosth.backend.entity.KycDocumentStatus;
import com.fasterxml.jackson.annotation.*;
import com.fasterxml.jackson.databind.JsonNode;
import java.util.*;
public record KycDecisionRequest(long expectedVersion,int submissionNumber,String decision,String remarks,
        List<DocumentDecision> documentDecisions,List<String> correctionFields){
    public record DocumentDecision(@JsonProperty("document_id") long documentId,KycDocumentStatus status,String reason){}
    @JsonCreator(mode=JsonCreator.Mode.DELEGATING) public static KycDecisionRequest parse(JsonNode body){
        KycRequestParser.fields(body,Set.of("expected_version","submission_number","decision","remarks","document_decisions","correction_fields"));
        long number=KycRequestParser.number(body,"submission_number",true);
        if(number>Integer.MAX_VALUE)throw KycException.conflict();
        String decision=KycRequestParser.text(body,"decision"),remarks=KycRequestParser.text(body,"remarks");
        if(!Set.of("APPROVED","REJECTED").contains(decision==null?"":decision))throw KycException.invalid(Map.of("decision","Use APPROVED or REJECTED"));
        if(remarks!=null&&remarks.length()>2000)throw KycException.invalid(Map.of("remarks","Maximum 2000 characters"));
        if("REJECTED".equals(decision)&&(remarks==null||remarks.isBlank()))throw KycException.invalid(Map.of("remarks","A helper-visible rejection reason is required"));
        JsonNode array=body.get("document_decisions");
        if(array==null||!array.isArray()||(array.size()!=4&&array.size()!=5))
            throw KycException.invalid(Map.of("document_decisions","Review every submitted document ID"));
        List<DocumentDecision> decisions=new ArrayList<>();
        for(JsonNode item:array){
            KycRequestParser.fields(item,Set.of("document_id","status","reason"));
            String status=KycRequestParser.text(item,"status"),reason=KycRequestParser.text(item,"reason");
            if(!Set.of("APPROVED","REJECTED").contains(status==null?"":status))throw KycException.invalid(Map.of("document_decisions","Use APPROVED or REJECTED"));
            if(reason!=null&&reason.length()>2000)throw KycException.invalid(Map.of("document_decisions","Maximum reason length is 2000"));
            if("REJECTED".equals(status)&&(reason==null||reason.isBlank()))throw KycException.invalid(Map.of("document_decisions","Each rejected document needs a reason"));
            decisions.add(new DocumentDecision(KycRequestParser.number(item,"document_id",true),KycDocumentStatus.valueOf(status),reason));
        }
        List<String> fields=new ArrayList<>();JsonNode corrections=body.get("correction_fields");
        if(corrections!=null&&!corrections.isNull()){
            if(!corrections.isArray()||corrections.size()>7)throw KycException.invalid(Map.of("correction_fields","Use personal-information field names"));
            for(JsonNode n:corrections){
                if(!n.isTextual()||!KycDraftPatchRequest.PERSONAL.contains(n.textValue()))throw KycException.invalid(Map.of("correction_fields","Unknown personal-information field"));
                fields.add(n.textValue());
            }
        }
        return new KycDecisionRequest(KycRequestParser.number(body,"expected_version",false),(int)number,decision,remarks,List.copyOf(decisions),List.copyOf(fields));
    }
    @Override public String toString(){return "KycDecisionRequest[REDACTED]";}
}
