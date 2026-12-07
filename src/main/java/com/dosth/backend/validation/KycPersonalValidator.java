package com.dosth.backend.validation;
import com.dosth.backend.common.exception.KycException;
import com.dosth.backend.dto.KycDraftPatchRequest;
import com.dosth.backend.entity.KycApplication;
import java.time.*;
import java.util.*;
import org.springframework.stereotype.Component;
@Component
public class KycPersonalValidator {
    public Map<String,Object> personal(KycApplication app){
        Map<String,Object> p=new LinkedHashMap<>();
        p.put("full_legal_name",app==null?null:app.fullLegalName());p.put("date_of_birth",app==null?null:app.dateOfBirth());
        p.put("address_line1",app==null?null:app.addressLine1());p.put("address_line2",app==null?null:app.addressLine2());
        p.put("city",app==null?null:app.city());p.put("state",app==null?null:app.state());p.put("pin_code",app==null?null:app.pinCode());
        return p;
    }
    public Map<String,Object> merge(KycApplication app,KycDraftPatchRequest request){
        Map<String,Object> p=personal(app);Map<String,String> errors=new LinkedHashMap<>();
        request.fields().forEach((field,value)->{
            if(!KycDraftPatchRequest.PERSONAL.contains(field)){errors.put("body","Unknown personal field");return;}
            if(value==null){p.put(field,null);return;}
            if(value.isBlank()){errors.put(field,"Use null to clear a field");return;}
            int max=switch(field){case "full_legal_name"->150;case "address_line1","address_line2"->250;case "pin_code"->6;case "date_of_birth"->10;default->100;};
            if(value.length()>max||value.chars().anyMatch(Character::isISOControl)){errors.put(field,"Invalid text or length");return;}
            if(field.equals("pin_code")&&!value.matches("[1-9][0-9]{5}")){errors.put(field,"A six-digit Indian PIN is required");return;}
            if(field.equals("full_legal_name")){
                String collapsed=value.trim().replaceAll("\\s+"," ");
                if(!collapsed.matches("^[\\p{L}][\\p{L} .'-]{1,149}$")){errors.put(field,"Full legal name must be 2-150 characters, start with a letter, and contain only letters, spaces, dots, hyphens, or apostrophes");return;}
                p.put(field,collapsed);
                return;
            }
            if(field.equals("date_of_birth")){
                try{
                    LocalDate date=LocalDate.parse(value);
                    LocalDate today=LocalDate.now(ZoneOffset.UTC);
                    if(!date.isBefore(today)){errors.put(field,"A past ISO date is required");return;}
                    if(date.isAfter(today.minusYears(18))){errors.put(field,"Helper must be at least 18 years old");return;}
                    p.put(field,date);
                }catch(Exception e){errors.put(field,"A past ISO date is required");}
            }else p.put(field,value);
        });
        if(!errors.isEmpty())throw KycException.invalid(errors);return p;
    }
    public Map<String,String> missing(KycApplication app){
        Map<String,String> errors=new LinkedHashMap<>();
        personal(app).forEach((field,value)->{if(!field.equals("address_line2")&&(value==null||value.toString().isBlank()))errors.put(field,"Required for submission");});
        return errors;
    }
}
