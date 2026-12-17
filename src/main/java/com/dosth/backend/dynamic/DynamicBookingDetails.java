package com.dosth.backend.dynamic;
import com.fasterxml.jackson.databind.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/** Public booking metadata only; enclosing booking APIs retain their existing ownership guards. */
@Component
public class DynamicBookingDetails {
 private final JdbcTemplate db;private final ObjectMapper json;
 public DynamicBookingDetails(JdbcTemplate db,ObjectMapper json){this.db=db;this.json=json;}
 /** One indexed SQL projection per booking; no extra database round-trip for each history row. */
 public String projection(){
  if(!Boolean.TRUE.equals(db.queryForObject("SELECT to_regclass(quote_ident(current_schema())||'.dynamic_booking_confirmations') IS NOT NULL",Boolean.class)))return "NULL::jsonb";
  return "(SELECT jsonb_build_object('quoteId',q.id::text,'pricingModel',q.pricing_model,'bookingDraft',c.financial_snapshot#>'{context_snapshot,bookingDraft}','configurationSnapshot',c.financial_snapshot->'configuration_snapshot','breakdown',c.financial_snapshot->'breakdown','appliedOffer',c.financial_snapshot#>'{context_snapshot,appliedOffer}') FROM dynamic_booking_confirmations c JOIN dynamic_booking_quotes q ON q.id=c.quote_id WHERE c.booking_id=b.id)";
 }
 public JsonNode parse(String value){
  if(value==null)return null;
  try {
   JsonNode parsed=json.readTree(value);
   if(!(parsed instanceof com.fasterxml.jackson.databind.node.ObjectNode result))return parsed;

   JsonNode config=result.path("configurationSnapshot");
   if(config.isObject()){
    var safe=json.createObjectNode();

    for(String key:java.util.List.of("currency","schemaVersion","categoryId","taskId","pricingModel","supportsInstant","supportsScheduled","executionDurationHours")){
     if(config.has(key)&&config.get(key).isValueNode())safe.set(key,config.get(key).deepCopy());
    }

    if(config.path("fields").isArray()){
     var fields=safe.putArray("fields");
     for(JsonNode field:config.path("fields")){
      var item=fields.addObject();
      for(String key:java.util.List.of("id","label","type","required","description","placeholder","displayOrder","maxLength","minimum","maximum","step")){
       if(field.has(key)&&field.get(key).isValueNode())item.set(key,field.get(key).deepCopy());
      }
      if(field.path("options").isArray()){
       var options=item.putArray("options");
       for(JsonNode option:field.path("options")){
        var entry=options.addObject();
        for(String key:java.util.List.of("value","label")){
         if(option.has(key)&&option.get(key).isTextual())entry.set(key,option.get(key).deepCopy());
        }
       }
      }
     }
    }

    for(String name:java.util.List.of("duration","quantity")){
     if(config.path(name).isObject()){
      var constraint=safe.putObject(name);
      for(String key:java.util.List.of("minimum","maximum","step","defaultValue","unitLabel")){
       if(config.path(name).has(key)&&config.path(name).get(key).isValueNode())constraint.set(key,config.path(name).get(key).deepCopy());
      }
     }
    }

    if(config.path("packages").isArray()){
     var packages=safe.putArray("packages");
     String selected=result.path("bookingDraft").path("packageId").asText();
     for(JsonNode p:config.path("packages")){
      if(!p.path("id").asText().equals(selected))continue;
      var item=packages.addObject();
      for(String key:java.util.List.of("id","name","description","active","displayOrder","estimatedDurationMinutes")){
       if(p.has(key)&&p.get(key).isValueNode())item.set(key,p.get(key).deepCopy());
      }
     }
    }

    result.set("configurationSnapshot",safe);
   }

   return result;
  }catch(com.fasterxml.jackson.core.JsonProcessingException e){
   throw new IllegalStateException("Invalid immutable booking details",e);
  }
 }
}
