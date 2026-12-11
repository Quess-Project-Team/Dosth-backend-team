package com.dosth.backend.validation;
import com.dosth.backend.common.exception.KycException;
import com.dosth.backend.dto.KycDraftPatchRequest;
import com.dosth.backend.entity.KycApplication;
import java.time.*;
import java.util.*;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;
@Component
public class KycPersonalValidator {
    private static final Pattern LEGAL_NAME_CHARACTERS=Pattern.compile("^[\\p{L}\\p{M} .'’\\-‐‑·]+$");
    private static final Pattern NAME_WHITESPACE=Pattern.compile("[\\p{Zs}\\s]+");
    private final Clock clock;
    public KycPersonalValidator(){this(Clock.systemUTC());}
    public KycPersonalValidator(Clock clock){this.clock=Objects.requireNonNull(clock).withZone(ZoneOffset.UTC);}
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
            String error=invalid(field,value);
            if(error!=null){errors.put(field,error);return;}
            p.put(field,field.equals("date_of_birth")?LocalDate.parse(value):
                field.equals("full_legal_name")?normalizeName(value):value);
        });
        if(!errors.isEmpty())throw KycException.invalid(errors);return p;
    }
    public Map<String,String> submissionErrors(KycApplication app){
        Map<String,String> errors=new LinkedHashMap<>();
        personal(app).forEach((field,value)->{
            if(!field.equals("address_line2")&&(value==null||value.toString().isBlank()))errors.put(field,"Required for submission");
            else if(value!=null){String error=invalid(field,value.toString());if(error!=null)errors.put(field,error);}
        });
        return errors;
    }
    private String invalid(String field,String value){
        if(value.isBlank())return "Use null to clear a field";
        int max=switch(field){case "full_legal_name"->150;case "address_line1","address_line2"->250;case "pin_code"->6;case "date_of_birth"->10;default->100;};
        if(value.length()>max||value.codePoints().anyMatch(Character::isISOControl))return "Invalid text or length";
        // Retain the approved Unicode/punctuation policy and PR25's invalid-character error.
        if(field.equals("full_legal_name")){
            String name=normalizeName(value);
            if(!LEGAL_NAME_CHARACTERS.matcher(name).matches())return "Full name must contain alphabets only.";
            if(name.codePointCount(0,name.length())<2||!Character.isLetter(name.codePointAt(0)))
                return "Full legal name must be 2-150 characters, start with a letter, and contain only letters, combining marks, spaces, dots, hyphens, apostrophes, or middle dots";
        }
        if((field.equals("city")||field.equals("state"))&&value.codePoints().allMatch(c->isNumber(c)||Character.isSpaceChar(c)))
            return "A geographical name cannot contain only numbers";
        if(field.equals("pin_code")){
            if(!IndianPinCodeValidator.hasValidFormat(value))return "A six-digit Indian PIN is required";
            if(!IndianPinCodeValidator.isValid(value))return "Enter a valid Indian PIN code";
        }
        if(field.equals("date_of_birth")){
            try{
                LocalDate date=LocalDate.parse(value),today=LocalDate.now(clock);
                if(!date.isBefore(today))return "A past ISO date is required";
                if(date.isAfter(today.minusYears(18)))return "Helper must be at least 18 years old";
            }
            catch(java.time.format.DateTimeParseException e){return "A past ISO date is required";}
        }
        return null;
    }
    private static String normalizeName(String value){return NAME_WHITESPACE.matcher(value).replaceAll(" ").trim();}
    private static boolean isNumber(int codePoint){
        int type=Character.getType(codePoint);
        return type==Character.DECIMAL_DIGIT_NUMBER||type==Character.LETTER_NUMBER||type==Character.OTHER_NUMBER;
    }
}
