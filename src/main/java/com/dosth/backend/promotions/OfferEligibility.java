package com.dosth.backend.promotions;
import com.dosth.backend.common.exception.ApiException;
import com.dosth.backend.dynamic.BookingQuoteService;
import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;
import java.time.Instant;
import java.util.*;
import static com.dosth.backend.promotions.BannerService.require;

@Service
public class OfferEligibility {
 public record Context(Long categoryId,Long taskId,String bookingMode,Instant scheduledAt,UUID quoteId){}
 private final JdbcTemplate db;private final ObjectMapper json;private final OfferManagement offers;private final ObjectProvider<BookingQuoteService> quotes;
 public OfferEligibility(JdbcTemplate db,ObjectMapper json,OfferManagement offers,ObjectProvider<BookingQuoteService> quotes){this.db=db;this.json=json;this.offers=offers;this.quotes=quotes;}
 private JsonNode tree(Object value){try{return json.readTree(value.toString());}catch(com.fasterxml.jackson.core.JsonProcessingException e){throw new IllegalStateException("Invalid stored eligibility snapshot",e);}}
 private String membership(JsonNode rules,String field,JsonNode value){if(!rules.has(field))return null;if(value.isMissingNode()||value.isNull())return "UNKNOWN";for(var allowed:rules.path(field))if(allowed.equals(value)||allowed.asText().equals(value.asText()))return null;return "INELIGIBLE";}
 private String bounds(JsonNode rules,String name,JsonNode value){for(String bound:List.of("minimum","maximum")){if(!rules.has(bound+name))continue;if(!value.isNumber())return "UNKNOWN";int comparison=value.decimalValue().compareTo(rules.path(bound+name).decimalValue());if(bound.equals("minimum")&&comparison<0||bound.equals("maximum")&&comparison>0)return "INELIGIBLE";}return null;}
 @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ) public List<ObjectNode> evaluate(long customer,Context context){
  if(db.queryForList("SELECT id FROM users WHERE id=? AND role='CUSTOMER' AND status='ACTIVE'",customer).isEmpty())throw new ApiException(HttpStatus.FORBIDDEN,"ACTIVE_CUSTOMER_REQUIRED","Active Customer required");
  require(context!=null&&context.categoryId()!=null&&context.categoryId()>0&&context.taskId()!=null&&context.taskId()>0&&Set.of("INSTANT","SCHEDULED").contains(context.bookingMode()==null?"":context.bookingMode()),"Valid offer context required");
  require(context.bookingMode().equals("INSTANT")?context.scheduledAt()==null:context.scheduledAt()!=null&&context.scheduledAt().isAfter(Instant.now()),"Invalid scheduled context");
  require(Boolean.TRUE.equals(db.queryForObject("SELECT EXISTS(SELECT 1 FROM tasks t JOIN categories c ON c.id=t.category_id WHERE t.id=? AND c.id=? AND t.active AND c.active)",Boolean.class,context.taskId(),context.categoryId())),"Active category/task binding required");
  BookingQuoteService.Quote quote=null;JsonNode draft=json.createObjectNode();
  if(context.quoteId()!=null){quote=quotes.getObject().read(customer,context.quoteId());JsonNode saved=tree(db.queryForObject("SELECT context_snapshot::text FROM dynamic_booking_quotes WHERE id=? AND customer_id=?",String.class,context.quoteId(),customer));
   require(quote.categoryId()==context.categoryId()&&quote.taskId()==context.taskId()&&quote.bookingMode().equals(context.bookingMode()),"Quote context mismatch");Instant scheduled=saved.path("scheduledAt").isTextual()?Instant.parse(saved.path("scheduledAt").asText()):null;require(Objects.equals(scheduled,context.scheduledAt()),"Scheduled quote context mismatch");draft=saved.path("bookingDraft");
  }
  var results=new ArrayList<ObjectNode>();Instant now=Instant.now();
  for(var row:db.queryForList("SELECT o.active,o.lock_version,v.* FROM booking_offers o JOIN booking_offer_versions v ON v.id=o.current_version_id WHERE o.active ORDER BY v.display_order,o.id")){
   var decision=decide(customer,row,context,quote==null?null:quote.pricingModel(),draft,quote==null?null:quote.breakdown());String status=decision.status(),reason=decision.reason();
   var result=json.createObjectNode();result.set("offer",offers.view(row,false));result.put("status",status);result.put("reason",reason);results.add(result);
  }
  return results;
 }
 public record Decision(String status,String reason){}
 public Decision decide(long customer,Map<String,Object> row,Context context,String model,JsonNode draft,com.dosth.backend.dynamic.DynamicPricingEngine.Price price){
  Instant now=Instant.now();
   String status="ELIGIBLE",reason=null;JsonNode rules=tree(row.get("eligibility_rules"));
   if(row.get("starts_at")!=null&&((java.sql.Timestamp)row.get("starts_at")).toInstant().isAfter(now)||row.get("ends_at")!=null&&!((java.sql.Timestamp)row.get("ends_at")).toInstant().isAfter(now)){status="INELIGIBLE";reason="Offer is outside its availability window";}
   var values=json.createObjectNode().put("categoryIds",context.categoryId()).put("taskIds",context.taskId()).put("bookingModes",context.bookingMode());if(model!=null)values.put("pricingModels",model);if(draft.hasNonNull("packageId"))values.set("packageIds",draft.path("packageId"));
   for(String field:List.of("categoryIds","taskIds","bookingModes","pricingModels","packageIds")){String decision=membership(rules,field,values.path(field));if("INELIGIBLE".equals(decision)){status=decision;reason="Booking does not match offer rules";}else if("UNKNOWN".equals(decision)&&!status.equals("INELIGIBLE")){status=decision;reason="Authoritative booking selection required";}}
   for(String name:List.of("DurationHours","Quantity")){String decision=bounds(rules,name,draft.path(name.equals("DurationHours")?"durationHours":"quantity"));if("INELIGIBLE".equals(decision)){status=decision;reason="Booking selection is outside offer bounds";}else if("UNKNOWN".equals(decision)&&!status.equals("INELIGIBLE")){status=decision;reason="Authoritative booking selection required";}}
   long used=db.queryForObject("SELECT count(*) FROM booking_offer_redemptions WHERE offer_id=? AND state='CONSUMED'",Long.class,row.get("offer_id")),own=db.queryForObject("SELECT count(*) FROM booking_offer_redemptions WHERE offer_id=? AND customer_id=? AND state='CONSUMED'",Long.class,row.get("offer_id"),customer);
   if(row.get("global_limit")!=null&&used>=((Number)row.get("global_limit")).longValue()||row.get("per_customer_limit")!=null&&own>=((Number)row.get("per_customer_limit")).longValue()){status="INELIGIBLE";reason="Redemption limit reached";}
   if(price==null){if(!status.equals("INELIGIBLE")){status="UNKNOWN";reason="Supply an owned authoritative quoteId to verify financial eligibility";}}
   else if(!price.currency().equals(row.get("currency").toString().trim())||price.subtotalMinor()<((Number)row.get("minimum_subtotal_minor")).longValue()||price.subtotalMinor()==0){status="INELIGIBLE";reason="Currency or minimum booking value does not match";}
  return new Decision(status,reason);
 }
}
