package com.dosth.backend.dynamic;
import com.fasterxml.jackson.databind.JsonNode;
import com.dosth.backend.common.exception.ApiException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import java.math.BigDecimal;
import java.util.*;
@Component
public class ServiceConfigurationValidator {
 private final DynamicFieldValidation fieldValidation;
 public ServiceConfigurationValidator(DynamicFieldValidation fieldValidation){this.fieldValidation=fieldValidation;}
 public void validate(String model,JsonNode d){
  require(d!=null&&d.isObject(),"definition must be an object");
  require(model!=null&&Set.of("HOURLY","FIXED","QUANTITY","PACKAGE").contains(model),"Invalid pricingModel");
  require(d.path("currency").isTextual()&&d.path("currency").asText().matches("[A-Z]{3}"),"Currency must be three uppercase letters");
  require(d.path("fields").isArray()&&d.path("fields").size()<=100,"fields must be a bounded array");
  Set<String> ids=new HashSet<>();
  for(JsonNode f:d.path("fields")){
   require(f.isObject()&&f.path("id").isTextual()&&f.path("id").asText().matches("[A-Za-z][A-Za-z0-9_]{0,63}")&&!Set.of("constructor","prototype","__proto__").contains(f.path("id").asText())&&ids.add(f.path("id").asText()),"Invalid or duplicate field id");
   require(f.path("label").isTextual()&&!f.path("label").asText().isBlank()&&f.path("label").asText().length()<=200,"Invalid field label");
   require(f.path("required").isBoolean(),"required must be boolean");
   for(String key:List.of("description","placeholder"))if(f.hasNonNull(key))require(f.path(key).isTextual()&&f.path(key).asText().length()<=4000,"Invalid field text metadata");
   if(f.hasNonNull("displayOrder"))require(f.path("displayOrder").isIntegralNumber()&&f.path("displayOrder").canConvertToInt()&&f.path("displayOrder").asInt()>=0,"Invalid field display order");

   String type=f.path("type").asText();require(Set.of("TEXT","TEXTAREA","NUMBER","SELECT","MULTI_SELECT","BOOLEAN").contains(type),"Invalid field type");
   if(type.equals("SELECT")||type.equals("MULTI_SELECT")){
    require(f.path("options").isArray()&&!f.path("options").isEmpty()&&f.path("options").size()<=100,"Select options required");Set<String> values=new HashSet<>();
    for(JsonNode o:f.path("options"))require(o.path("value").isTextual()&&!o.path("value").asText().isBlank()&&values.add(o.path("value").asText())&&o.path("label").isTextual()&&!o.path("label").asText().isBlank(),"Invalid or duplicate option");
   }
   if(f.has("maxLength"))require(f.path("maxLength").isIntegralNumber()&&f.path("maxLength").canConvertToInt()&&f.path("maxLength").asInt()>0&&f.path("maxLength").asInt()<=10000,"Invalid maxLength");
   if(type.equals("NUMBER")){
    for(String key:List.of("minimum","maximum","step"))if(f.has(key))require(boundedNumber(f.path(key)),"Invalid numeric field constraint");
    if(f.has("step"))require(f.path("step").decimalValue().signum()>0,"Field step must be positive");
    if(f.has("minimum")&&f.has("maximum"))require(f.path("minimum").decimalValue().compareTo(f.path("maximum").decimalValue())<=0,"Invalid numeric field range");
   }
  }
  for(JsonNode f:d.path("fields"))if(f.has("defaultValue")){
   var supplied=com.fasterxml.jackson.databind.node.JsonNodeFactory.instance.objectNode();supplied.set(f.path("id").asText(),f.get("defaultValue"));
   var single=com.fasterxml.jackson.databind.node.JsonNodeFactory.instance.arrayNode().add(f);fieldValidation.validate(single,supplied);
  }
  if(d.hasNonNull("executionDurationHours"))require(!model.equals("HOURLY")&&boundedNumber(d.path("executionDurationHours"))&&d.path("executionDurationHours").decimalValue().compareTo(new BigDecimal("0.5"))>=0&&d.path("executionDurationHours").decimalValue().compareTo(new BigDecimal("24"))<=0&&d.path("executionDurationHours").decimalValue().remainder(new BigDecimal("0.5")).signum()==0,"Invalid non-hourly execution duration");
  switch(model){
   case "HOURLY" -> {constraint(d.path("duration"));require(!d.hasNonNull("hourlyRateMinor"),"Hourly rates are managed through existing category rate history");}
   case "FIXED" -> money(d.path("priceMinor"));
   case "QUANTITY" -> {constraint(d.path("quantity"));money(d.path("unitPriceMinor"));}
   case "PACKAGE" -> {
    require(d.path("packages").isArray()&&!d.path("packages").isEmpty()&&d.path("packages").size()<=100,"Packages required");Set<String> packageIds=new HashSet<>();
    for(JsonNode p:d.path("packages")){
     require(p.path("id").isTextual()&&!p.path("id").asText().isBlank()&&p.path("id").asText().equals(p.path("id").asText().trim())&&p.path("id").asText().length()<=100&&!Set.of("constructor","prototype","__proto__").contains(p.path("id").asText())&&packageIds.add(p.path("id").asText()),"Invalid package id");
     require(p.path("name").isTextual()&&!p.path("name").asText().isBlank()&&p.path("name").asText().length()<=200&&p.path("active").isBoolean(),"Invalid package");money(p.path("priceMinor"));if(p.hasNonNull("description"))require(p.path("description").isTextual()&&p.path("description").asText().length()<=4000,"Invalid package description");if(p.hasNonNull("displayOrder"))require(p.path("displayOrder").isIntegralNumber()&&p.path("displayOrder").canConvertToInt()&&p.path("displayOrder").asInt()>=0,"Invalid package ordering");
    }
   }
  }
 }

 private static boolean boundedNumber(JsonNode n) {
    if (n == null || !n.isNumber()) {
        return false;
    }
    try {
        BigDecimal value = n.decimalValue();
        return value.precision() <= 32
            && Math.abs((long) value.scale()) <= 32;
    } catch (NumberFormatException | ArithmeticException ex) {
        return false;
    }
 }
 private void money(JsonNode n){require(n.isIntegralNumber()&&n.canConvertToLong()&&n.longValue()>=0&&n.longValue()<=9007199254740991L,"Money must be nonnegative safe integer minor units");}
 private void constraint(JsonNode n){
  require(n.isObject(),"Numeric constraints required");for(String k:List.of("minimum","maximum","step","defaultValue"))require(boundedNumber(n.path(k)),"Bounded numeric constraint value required");
  BigDecimal min=n.path("minimum").decimalValue(),max=n.path("maximum").decimalValue(),step=n.path("step").decimalValue(),value=n.path("defaultValue").decimalValue();
  require(min.signum()>=0&&max.compareTo(min)>=0&&step.signum()>0&&value.compareTo(min)>=0&&value.compareTo(max)<=0,"Invalid numeric constraint range");
  require(max.subtract(min).remainder(step).signum()==0&&value.subtract(min).remainder(step).signum()==0,"Constraint values must align to step");
  require(n.path("unitLabel").isTextual()&&!n.path("unitLabel").asText().isBlank(),"Unit label required");
 }
 public static void require(boolean valid,String message){if(!valid)throw new ApiException(HttpStatus.BAD_REQUEST,"INVALID_SERVICE_CONFIGURATION",message);}
}
