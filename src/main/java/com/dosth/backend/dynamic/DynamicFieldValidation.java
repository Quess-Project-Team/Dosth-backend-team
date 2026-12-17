package com.dosth.backend.dynamic;
import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.*;
import org.springframework.stereotype.Component;
import java.math.*;
import java.util.*;
import static com.dosth.backend.dynamic.ServiceConfigurationValidator.require;
@Component
public class DynamicFieldValidation {
 public ObjectNode validate(JsonNode fields,JsonNode values){
  require(fields!=null&&fields.isArray()&&fields.size()<=100,"Invalid field definitions");require(values!=null&&values.isObject(),"fieldValues must be an object");
  Set<String> ids=new HashSet<>();ObjectNode result=JsonNodeFactory.instance.objectNode();
  for(JsonNode f:fields){
   require(f.isObject()&&f.path("id").isTextual()&&!f.path("id").asText().isBlank()&&ids.add(f.path("id").asText())&&f.path("required").isBoolean(),"Invalid field definition");
   String id=f.path("id").asText(),type=f.path("type").asText();require(Set.of("TEXT","TEXTAREA","NUMBER","SELECT","MULTI_SELECT","BOOLEAN").contains(type),"Invalid field type");
   JsonNode value=values.get(id);if(value==null&&f.has("defaultValue"))value=f.get("defaultValue");
   if(value==null||value.isNull()){require(!f.path("required").asBoolean(),"Required field missing: "+id);if(value!=null)result.putNull(id);continue;}
   switch(type){
    case "TEXT","TEXTAREA" -> {require(value.isTextual(),"Expected text: "+id);require(!f.path("required").asBoolean()||!value.textValue().isBlank(),"Required text missing: "+id);int max=f.path("maxLength").asInt(10000);require(max>0&&max<=10000&&value.textValue().length()<=max,"Text length exceeded: "+id);}
    case "BOOLEAN" -> require(value.isBoolean(),"Expected boolean: "+id);
    case "SELECT","MULTI_SELECT" -> {
     require(f.path("options").isArray()&&!f.path("options").isEmpty(),"Select options missing");Set<String> allowed=new HashSet<>();for(JsonNode o:f.path("options"))require(o.path("value").isTextual()&&allowed.add(o.path("value").asText()),"Invalid select options");
     if(type.equals("SELECT"))require(value.isTextual()&&allowed.contains(value.asText()),"Invalid selection: "+id);
     else {require(value.isArray()&&value.size()<=allowed.size()&&(!f.path("required").asBoolean()||!value.isEmpty()),"Invalid multi-selection: "+id);Set<String> selected=new HashSet<>();for(JsonNode item:value)require(item.isTextual()&&allowed.contains(item.asText())&&selected.add(item.asText()),"Invalid or duplicate selection: "+id);}
    }
    case "NUMBER" -> {
     require(value.isNumber()&&Double.isFinite(value.doubleValue()),"Expected finite number: "+id);BigDecimal number=value.decimalValue();require(number.precision()<=32&&Math.abs((long)number.scale())<=32,"Number precision exceeded");
     for(String key:List.of("minimum","maximum","step"))if(f.has(key))require(f.get(key).isNumber()&&Double.isFinite(f.get(key).doubleValue())&&f.get(key).decimalValue().precision()<=32&&Math.abs((long)f.get(key).decimalValue().scale())<=32,"Invalid numeric definition");
     if(f.has("minimum"))require(number.compareTo(f.get("minimum").decimalValue())>=0,"Number below minimum: "+id);
     if(f.has("maximum"))require(number.compareTo(f.get("maximum").decimalValue())<=0,"Number above maximum: "+id);
     if(f.has("step")){BigDecimal step=f.get("step").decimalValue(),base=f.path("minimum").isNumber()?f.get("minimum").decimalValue():BigDecimal.ZERO;require(step.signum()>0&&step.precision()<=32&&Math.abs((long)step.scale())<=32,"Invalid step");BigDecimal units=number.subtract(base).divide(step,MathContext.DECIMAL128),rounded=units.setScale(0,RoundingMode.HALF_UP);require(units.subtract(rounded).abs().compareTo(new BigDecimal("0.00000001"))<=0,"Invalid numeric increment: "+id);value=DecimalNode.valueOf(base.add(step.multiply(rounded)));}
    }
   }
   result.set(id,value.deepCopy());
  }
  values.fieldNames().forEachRemaining(id->require(ids.contains(id),"Unknown field"));return result;
 }
}
