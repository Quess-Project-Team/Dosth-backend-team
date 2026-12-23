package com.dosth.backend.dynamic;
import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.dosth.backend.common.exception.ApiException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.*;
import java.time.Instant;
import java.util.*;
@RestController
public class CustomerServiceConfigurationController {
 private final JdbcTemplate db;private final ObjectMapper json;private final DirectBookingFallbackPricing fallbackPricing;
 @Autowired
 public CustomerServiceConfigurationController(JdbcTemplate db,ObjectMapper json,DirectBookingFallbackPricing fallbackPricing){this.db=db;this.json=json;this.fallbackPricing=fallbackPricing;}
 public CustomerServiceConfigurationController(JdbcTemplate db,ObjectMapper json){this(db,json,null);}
 @GetMapping("/api/v1/categories/{category}/tasks/{task}/form-config")
 public JsonNode read(@PathVariable long category,@PathVariable long task,
   @RequestParam(required=false) String assignmentMode){
  String normalizedMode=null;
  if(assignmentMode!=null&&!assignmentMode.isBlank()){
   normalizedMode=assignmentMode.trim().toUpperCase(Locale.ROOT);
   if(!Set.of("AUTOMATIC","DIRECT").contains(normalizedMode))
    throw new ApiException(HttpStatus.BAD_REQUEST,"INVALID_ASSIGNMENT_MODE","assignmentMode must be AUTOMATIC or DIRECT");
  }
  var rows=db.queryForList("SELECT r.* FROM service_configurations s JOIN service_configuration_revisions r ON r.id=s.published_revision_id AND r.configuration_id=s.id JOIN tasks t ON t.id=s.task_id JOIN categories c ON c.id=t.category_id WHERE c.id=? AND t.id=? AND c.active AND t.active AND s.active AND r.state='PUBLISHED' AND (r.effective_from IS NULL OR r.effective_from<=now()) AND (r.effective_until IS NULL OR r.effective_until>now())",category,task);
  if(rows.isEmpty()){
   if("DIRECT".equals(normalizedMode)&&fallbackPricing!=null){
    ObjectNode fallbackDef=fallbackPricing.buildFallbackDefinition(category,task,Instant.now())
      .orElseThrow(()->new ApiException(HttpStatus.NOT_FOUND,"SERVICE_CONFIGURATION_NOT_FOUND","Published service configuration not available"));
    ObjectNode result=json.createObjectNode();
    result.put("schemaVersion",DirectBookingFallbackPricing.FALLBACK_SCHEMA_VERSION);
    result.put("categoryId",category);
    result.put("taskId",task);
    result.put("pricingModel","HOURLY");
    result.put("supportsInstant",true);
    result.put("supportsScheduled",false);
    result.set("fields",fallbackDef.path("fields").deepCopy());
    result.set("duration",fallbackDef.path("duration").deepCopy());
    return result;
   }
   throw new ApiException(HttpStatus.NOT_FOUND,"SERVICE_CONFIGURATION_NOT_FOUND","Published service configuration not available");
  }
  var row=rows.getFirst();JsonNode d;try{d=json.readTree(row.get("definition").toString());}catch(com.fasterxml.jackson.core.JsonProcessingException e){throw new IllegalStateException("Invalid published configuration",e);}
  ObjectNode result=json.createObjectNode();result.put("schemaVersion",((Number)row.get("schema_version")).intValue());result.put("categoryId",category);result.put("taskId",task);String model=(String)row.get("pricing_model");result.put("pricingModel",model);result.put("supportsInstant",(Boolean)row.get("supports_instant"));result.put("supportsScheduled",(Boolean)row.get("supports_scheduled"));result.set("fields",d.path("fields").deepCopy());
  if(model.equals("HOURLY"))result.set("duration",d.path("duration").deepCopy());
  if(model.equals("QUANTITY"))result.set("quantity",d.path("quantity").deepCopy());
  if(model.equals("PACKAGE")){
   var packages=new ArrayList<JsonNode>();d.path("packages").forEach(p->{if(p.path("active").asBoolean())packages.add(p);});packages.sort(Comparator.comparingInt((JsonNode p)->p.path("displayOrder").asInt(0)).thenComparing(p->p.path("id").asText()));var array=result.putArray("packages");
   for(var p:packages){var item=array.addObject();for(String key:List.of("id","name","description","active","displayOrder","estimatedDurationMinutes","inclusions"))if(p.has(key))item.set(key,p.get(key).deepCopy());}
  }
  return result;
 }
}
