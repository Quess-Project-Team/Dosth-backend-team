package com.dosth.backend.dynamic;
import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.dosth.backend.common.exception.ApiException;
import com.dosth.backend.config.ScheduledFulfilmentProperties;
import com.dosth.backend.repository.CustomerCatalogRepository;
import org.springframework.core.env.Environment;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;
import java.math.BigDecimal;
import java.time.*;
import java.util.*;
import static com.dosth.backend.dynamic.ServiceConfigurationValidator.require;
@Service
public class BookingQuoteService {
 public record Request(JsonNode bookingDraft,String bookingMode,String addressText,BigDecimal latitude,BigDecimal longitude,Instant scheduledAt,String offerId,String assignmentMode,Long selectedHelperId){
  public Request(JsonNode bookingDraft,String bookingMode,String addressText,BigDecimal latitude,BigDecimal longitude,Instant scheduledAt,String offerId){this(bookingDraft,bookingMode,addressText,latitude,longitude,scheduledAt,offerId,null,null);}
 }
 public record Quote(String quoteId,int schemaVersion,long categoryId,long taskId,String pricingModel,String bookingMode,Instant createdAt,Instant expiresAt,DynamicPricingEngine.Price breakdown,Object appliedOffer,String assignmentMode,Long selectedHelperId){
  public Quote(String quoteId,int schemaVersion,long categoryId,long taskId,String pricingModel,String bookingMode,Instant createdAt,Instant expiresAt,DynamicPricingEngine.Price breakdown,Object appliedOffer){this(quoteId,schemaVersion,categoryId,taskId,pricingModel,bookingMode,createdAt,expiresAt,breakdown,appliedOffer,"AUTOMATIC",null);}
 }
 private final com.dosth.backend.promotions.PromotionalDiscounts discounts;private final DynamicBookingClock time;private final JdbcTemplate db;private final ObjectMapper json;private final Environment env;private final DynamicPricingEngine pricing;private final DynamicFieldValidation fields;private final CustomerCatalogRepository catalog;
 private final DirectBookingEligibility directEligibility;
 private final DirectBookingFallbackPricing fallbackPricing;
 private final ScheduledBookingTimePolicy scheduledTimePolicy;
 public BookingQuoteService(JdbcTemplate db,ObjectMapper json,Environment env,DynamicPricingEngine pricing,DynamicFieldValidation fields,CustomerCatalogRepository catalog,DynamicBookingClock time,com.dosth.backend.promotions.PromotionalDiscounts discounts,DirectBookingEligibility directEligibility){this(db,json,env,pricing,fields,catalog,time,discounts,directEligibility,null);}
 @org.springframework.beans.factory.annotation.Autowired
 public BookingQuoteService(JdbcTemplate db,ObjectMapper json,Environment env,DynamicPricingEngine pricing,DynamicFieldValidation fields,CustomerCatalogRepository catalog,DynamicBookingClock time,com.dosth.backend.promotions.PromotionalDiscounts discounts,DirectBookingEligibility directEligibility,DirectBookingFallbackPricing fallbackPricing,ScheduledFulfilmentProperties scheduledPolicy){this.discounts=discounts;this.time=time;this.db=db;this.json=json;this.env=env;this.pricing=pricing;this.fields=fields;this.catalog=catalog;this.directEligibility=directEligibility;this.fallbackPricing=fallbackPricing;this.scheduledTimePolicy=new ScheduledBookingTimePolicy(scheduledPolicy);}
 public BookingQuoteService(JdbcTemplate db,ObjectMapper json,Environment env,DynamicPricingEngine pricing,DynamicFieldValidation fields,CustomerCatalogRepository catalog,DynamicBookingClock time,com.dosth.backend.promotions.PromotionalDiscounts discounts,DirectBookingEligibility directEligibility,DirectBookingFallbackPricing fallbackPricing){this(db,json,env,pricing,fields,catalog,time,discounts,directEligibility,fallbackPricing,ScheduledFulfilmentProperties.defaults());}
 private ApiException unavailable(){return new ApiException(HttpStatus.SERVICE_UNAVAILABLE,"QUOTE_POLICY_UNAPPROVED","Quote policy is not approved or configured");}
 private ApiException missing(){return new ApiException(HttpStatus.NOT_FOUND,"SERVICE_CONFIGURATION_NOT_FOUND","Published configuration unavailable");}
 @Transactional(isolation=Isolation.REPEATABLE_READ) public Quote create(long customer,Request request){
  if(!env.getProperty("dynamic.booking.quote-policy-approved",Boolean.class,false))throw unavailable();
  String ttlValue=env.getProperty("dynamic.booking.quote-ttl");if(ttlValue==null)throw unavailable();Duration ttl;try{ttl=Duration.parse(ttlValue);if(ttl.isZero()||ttl.isNegative())throw unavailable();}catch(IllegalArgumentException e){throw unavailable();}
  if(db.queryForList("SELECT id FROM users WHERE id=? AND role='CUSTOMER' AND status='ACTIVE' FOR SHARE",Long.class,customer).isEmpty())throw new ApiException(HttpStatus.FORBIDDEN,"ACTIVE_CUSTOMER_REQUIRED","Active Customer required");
  require(request!=null&&request.bookingDraft()!=null&&request.bookingDraft().isObject(),"Booking draft required");JsonNode draft=request.bookingDraft();
  require(draft.path("categoryId").isIntegralNumber()&&draft.path("categoryId").canConvertToLong()&&draft.path("categoryId").asLong()>0&&draft.path("taskId").isIntegralNumber()&&draft.path("taskId").canConvertToLong()&&draft.path("taskId").asLong()>0,"Valid category and task required");
  long category=draft.path("categoryId").asLong(),task=draft.path("taskId").asLong();
  require(request.addressText()!=null&&!request.addressText().isBlank()&&request.addressText().length()<=500,"Service address required");
  require(request.latitude()!=null&&request.longitude()!=null&&request.latitude().abs().compareTo(new BigDecimal("90"))<=0&&request.longitude().abs().compareTo(new BigDecimal("180"))<=0,"Valid coordinates required");
  require(request.latitude().precision()<=32&&Math.abs((long)request.latitude().scale())<=32&&request.longitude().precision()<=32&&Math.abs((long)request.longitude().scale())<=32,"Coordinate precision exceeded");
  require(request.bookingMode()!=null&&Set.of("INSTANT","SCHEDULED").contains(request.bookingMode()),"Booking mode required");
  String assignmentMode=request.assignmentMode()==null||request.assignmentMode().isBlank()?"AUTOMATIC":request.assignmentMode().trim().toUpperCase(Locale.ROOT);
  if(!Set.of("AUTOMATIC","DIRECT").contains(assignmentMode))throw new ApiException(HttpStatus.BAD_REQUEST,"INVALID_ASSIGNMENT_MODE","assignmentMode must be AUTOMATIC or DIRECT");
  if(assignmentMode.equals("DIRECT")&&(request.selectedHelperId()==null||request.selectedHelperId()<=0))throw new ApiException(HttpStatus.BAD_REQUEST,"INVALID_SELECTED_HELPER","A positive selectedHelperId is required for direct booking");
  if(assignmentMode.equals("AUTOMATIC")&&request.selectedHelperId()!=null)throw new ApiException(HttpStatus.BAD_REQUEST,"SELECTED_HELPER_NOT_ALLOWED","selectedHelperId is only valid with DIRECT assignmentMode");
  if(assignmentMode.equals("DIRECT")&&request.bookingMode().equals("SCHEDULED"))directEligibility.requireDirectScheduledBookingEnabled();
  Instant now=time.now(),expiry;try{expiry=now.plus(ttl).truncatedTo(java.time.temporal.ChronoUnit.MICROS);if(!expiry.isAfter(now))throw unavailable();}catch(DateTimeException|ArithmeticException e){throw unavailable();}
  if(request.bookingMode().equals("SCHEDULED")){
   if(!env.getProperty("dynamic.booking.scheduling-policy-approved",Boolean.class,false))throw unavailable();
   validateScheduledTime(request.scheduledAt(),now);
  }else require(request.scheduledAt()==null,"Instant booking must not include scheduledAt");
  var rows=db.queryForList("SELECT s.id AS configuration_id,r.* FROM service_configurations s JOIN service_configuration_revisions r ON r.id=s.published_revision_id AND r.configuration_id=s.id JOIN tasks t ON t.id=s.task_id JOIN categories c ON c.id=t.category_id WHERE c.id=? AND t.id=? AND c.active AND t.active AND s.active AND r.state='PUBLISHED' AND (r.effective_from IS NULL OR r.effective_from<=?::timestamptz) AND (r.effective_until IS NULL OR r.effective_until>?::timestamptz)",category,task,now.toString(),now.toString());
  Long configurationId;Long revisionId;int schema;String model;JsonNode definition;String pricingSource;
  if(!rows.isEmpty()){
   var row=rows.getFirst();configurationId=((Number)row.get("configuration_id")).longValue();revisionId=((Number)row.get("id")).longValue();
   schema=((Number)row.get("schema_version")).intValue();require(draft.path("schemaVersion").isIntegralNumber()&&draft.path("schemaVersion").canConvertToInt()&&draft.path("schemaVersion").asInt()==schema,"Unsupported configuration schemaVersion");
   require(Boolean.TRUE.equals(row.get(request.bookingMode().equals("INSTANT")?"supports_instant":"supports_scheduled")),"Booking mode unavailable for this service");
   try{definition=json.readTree(row.get("definition").toString());}catch(com.fasterxml.jackson.core.JsonProcessingException e){throw new IllegalStateException("Invalid stored configuration",e);}
   model=(String)row.get("pricing_model");pricingSource=DirectBookingFallbackPricing.SOURCE_SERVICE_CONFIGURATION;
  }else if(fallbackPricing!=null&&assignmentMode.equals("DIRECT")&&request.bookingMode().equals("INSTANT")){
   if(!env.getProperty("dynamic.booking.pricing-approved",Boolean.class,false))throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE,"DYNAMIC_PRICING_POLICY_UNAPPROVED","Dynamic pricing policy has not been approved");
   var fallbackDef=fallbackPricing.buildFallbackDefinition(category,task,now).orElseThrow(this::missing);
   configurationId=null;revisionId=null;schema=DirectBookingFallbackPricing.FALLBACK_SCHEMA_VERSION;
   require(draft.path("schemaVersion").isIntegralNumber()&&draft.path("schemaVersion").canConvertToInt()&&draft.path("schemaVersion").asInt()==schema,"Unsupported configuration schemaVersion");
   definition=fallbackDef;model="HOURLY";pricingSource=DirectBookingFallbackPricing.SOURCE_CATEGORY_RATE_FALLBACK;
  }else if(fallbackPricing!=null&&request.bookingMode().equals("SCHEDULED")){
   if(!env.getProperty("dynamic.booking.pricing-approved",Boolean.class,false))throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE,"DYNAMIC_PRICING_POLICY_UNAPPROVED","Dynamic pricing policy has not been approved");
   var fallbackDef=fallbackPricing.buildScheduledFallbackDefinition(category,task,now).orElseThrow(this::missing);
   configurationId=null;revisionId=null;schema=DirectBookingFallbackPricing.FALLBACK_SCHEMA_VERSION;
   require(draft.path("schemaVersion").isIntegralNumber()&&draft.path("schemaVersion").canConvertToInt()&&draft.path("schemaVersion").asInt()==schema,"Unsupported configuration schemaVersion");
   definition=fallbackDef;model="HOURLY";pricingSource=DirectBookingFallbackPricing.SOURCE_CATEGORY_RATE_FALLBACK;
  }else throw missing();
  ObjectNode normalized=json.createObjectNode();for(String key:List.of("categoryId","taskId","schemaVersion","durationHours","quantity","packageId"))if(draft.has(key))normalized.set(key,draft.get(key).deepCopy());normalized.set("fieldValues",fields.validate(definition.path("fields"),draft.path("fieldValues")));
  var price=pricing.price(category,model,definition,normalized);require(price.totalMinor()<=999999999999L,"Amount exceeds booking and billing storage capacity");
  if(assignmentMode.equals("DIRECT")){
   BigDecimal duration=serviceDuration(model,normalized,definition);
   if(request.bookingMode().equals("SCHEDULED")){
    directEligibility.requireScheduledEligible(request.selectedHelperId().longValue(),category,task,
        configurationId,request.latitude(),request.longitude(),duration,request.scheduledAt(),now);
   }else{
    directEligibility.requireEligible(request.selectedHelperId().longValue(),category,task,
        configurationId,request.latitude(),request.longitude(),duration,now);
   }
  }
  var rate=catalog.getCategoryFormConfig(category).orElseThrow(this::missing);ObjectNode rateSnapshot=json.valueToTree(rate);
  var rateVersions=db.queryForList("SELECT id,effective_from FROM category_rates WHERE category_id=? AND effective_from<=now() AND (effective_to IS NULL OR effective_to>now()) ORDER BY effective_from DESC LIMIT 1",category);if(!rateVersions.isEmpty())rateSnapshot.set("rateVersion",json.valueToTree(rateVersions.getFirst()));
  com.dosth.backend.promotions.PromotionalDiscounts.Selection promotion=null;if(request.offerId()!=null){promotion=discounts.apply(customer,request.offerId(),request,model,normalized,price,rate.commissionPercent());price=promotion.price();}
  UUID id=UUID.randomUUID();ObjectNode context=json.valueToTree(request);context.set("bookingDraft",normalized);if(promotion!=null){context.set("offerSnapshot",promotion.snapshot());context.set("appliedOffer",promotion.applied());}
  db.update("INSERT INTO dynamic_booking_quotes(id,customer_id,configuration_id,revision_id,pricing_source,pricing_model,booking_mode,context_snapshot,configuration_snapshot,rate_snapshot,breakdown,created_at,expires_at) VALUES (?,?,?,?,?,?,?,?::jsonb,?::jsonb,?::jsonb,?::jsonb,?::timestamptz,?::timestamptz)",id,customer,configurationId,revisionId,pricingSource,model,request.bookingMode(),context.toString(),definition.toString(),rateSnapshot.toString(),json.valueToTree(price).toString(),now.toString(),expiry.toString());
  return new Quote(id.toString(),schema,category,task,model,request.bookingMode(),now,expiry,price,promotion==null?null:promotion.applied(),assignmentMode,request.selectedHelperId());
 }
 @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ) public Quote read(long customer,UUID id){
  if(!env.getProperty("dynamic.booking.quote-policy-approved",Boolean.class,false))throw unavailable();
  if(db.queryForList("SELECT id FROM users WHERE id=? AND role='CUSTOMER' AND status='ACTIVE'",Long.class,customer).isEmpty())throw new ApiException(HttpStatus.FORBIDDEN,"ACTIVE_CUSTOMER_REQUIRED","Active Customer required");
  var rows=db.queryForList("SELECT q.*,r.schema_version FROM dynamic_booking_quotes q LEFT JOIN service_configuration_revisions r ON r.id=q.revision_id WHERE q.id=? AND q.customer_id=?",id,customer);
  if(rows.isEmpty())throw new ApiException(HttpStatus.NOT_FOUND,"QUOTE_NOT_FOUND","Quote not found");var q=rows.getFirst();Instant expiry=((java.sql.Timestamp)q.get("expires_at")).toInstant();
  if(!time.now().isBefore(expiry))throw new ApiException(HttpStatus.GONE,"QUOTE_EXPIRED","Create a fresh quote");
  if(!q.get("state").equals("OPEN"))throw new ApiException(HttpStatus.CONFLICT,"QUOTE_UNAVAILABLE","Quote is no longer available");
  try{
   var context=json.readTree(q.get("context_snapshot").toString());var draft=context.path("bookingDraft");long category=draft.path("categoryId").asLong(),task=draft.path("taskId").asLong();
   Instant now=time.now();
   Instant scheduledAt=context.path("scheduledAt").isTextual()?Instant.parse(context.path("scheduledAt").asText()):null;
   if("SCHEDULED".equals(q.get("booking_mode")))validateScheduledTime(scheduledAt,now);
   String pricingSource=q.get("pricing_source")==null?DirectBookingFallbackPricing.SOURCE_SERVICE_CONFIGURATION:q.get("pricing_source").toString();
   Long configurationId=q.get("configuration_id")==null?null:((Number)q.get("configuration_id")).longValue();
   int schemaVersion;
   if(DirectBookingFallbackPricing.SOURCE_CATEGORY_RATE_FALLBACK.equals(pricingSource)){
     boolean supported="SCHEDULED".equals(q.get("booking_mode"))
         ?fallbackPricing!=null&&fallbackPricing.supportsScheduledFallback(category,task,now)
         :fallbackPricing!=null&&fallbackPricing.supportsInstantFallback(category,task,now);
     if(!supported)throw new ApiException(HttpStatus.CONFLICT,"QUOTE_STALE","Service configuration or fallback rate changed; create a fresh quote");
    schemaVersion=DirectBookingFallbackPricing.FALLBACK_SCHEMA_VERSION;
   }else{
    boolean current=Boolean.TRUE.equals(db.queryForObject("SELECT EXISTS(SELECT 1 FROM service_configurations s JOIN tasks t ON t.id=s.task_id JOIN categories c ON c.id=t.category_id JOIN service_configuration_revisions r ON r.id=s.published_revision_id WHERE s.id=? AND s.published_revision_id=? AND s.active AND c.active AND t.active AND t.id=? AND c.id=? AND (r.effective_from IS NULL OR r.effective_from<=?::timestamptz) AND (r.effective_until IS NULL OR r.effective_until>?::timestamptz))",Boolean.class,q.get("configuration_id"),q.get("revision_id"),task,category,now.toString(),now.toString()));
    if(!current)throw new ApiException(HttpStatus.CONFLICT,"QUOTE_STALE","Service configuration changed; create a fresh quote");
    schemaVersion=((Number)q.get("schema_version")).intValue();
   }
   String assignmentMode=context.path("assignmentMode").asText("AUTOMATIC").toUpperCase(Locale.ROOT);
   Long selectedHelperId=context.path("selectedHelperId").canConvertToLong()&&context.path("selectedHelperId").isIntegralNumber()?context.path("selectedHelperId").asLong():null;
   if(assignmentMode.equals("DIRECT")){
    BigDecimal duration=serviceDuration(q.get("pricing_model").toString(),draft,json.readTree(q.get("configuration_snapshot").toString()));
    if("SCHEDULED".equals(q.get("booking_mode"))){
     directEligibility.requireScheduledEligible(selectedHelperId==null?0:selectedHelperId,category,task,
         configurationId,context.path("latitude").decimalValue(),context.path("longitude").decimalValue(),
         duration,scheduledAt,now);
    }else{
     directEligibility.requireEligible(selectedHelperId==null?0:selectedHelperId,category,task,
         configurationId,context.path("latitude").decimalValue(),context.path("longitude").decimalValue(),
         duration,now);
    }
   }
   var savedRate=json.readTree(q.get("rate_snapshot").toString());var rate=catalog.getCategoryFormConfig(category).orElseThrow(this::missing);
   var versions=db.queryForList("SELECT id FROM category_rates WHERE category_id=? AND effective_from<=now() AND (effective_to IS NULL OR effective_to>now()) ORDER BY effective_from DESC LIMIT 1",category);
   boolean sameVersion=versions.isEmpty()?!savedRate.has("rateVersion"):savedRate.has("rateVersion")&&savedRate.path("rateVersion").path("id").asLong()==((Number)versions.getFirst().get("id")).longValue();
   if(!sameVersion||savedRate.path("hourlyRate").decimalValue().compareTo(rate.hourlyRate())!=0||savedRate.path("minimumHours").decimalValue().compareTo(rate.minimumHours())!=0||savedRate.path("commissionPercent").decimalValue().compareTo(rate.commissionPercent())!=0)throw new ApiException(HttpStatus.CONFLICT,"QUOTE_STALE","Rate changed; create a fresh quote");
   if(context.hasNonNull("offerSnapshot")){var request=new Request(draft,q.get("booking_mode").toString(),context.path("addressText").asText(),context.path("latitude").decimalValue(),context.path("longitude").decimalValue(),context.path("scheduledAt").isTextual()?Instant.parse(context.path("scheduledAt").asText()):null,context.path("offerId").asText());discounts.verify(customer,context.path("offerSnapshot"),request,q.get("pricing_model").toString(),draft,savedRate.path("commissionPercent").decimalValue());}
   return new Quote(id.toString(),schemaVersion,category,task,(String)q.get("pricing_model"),(String)q.get("booking_mode"),((java.sql.Timestamp)q.get("created_at")).toInstant(),expiry,json.treeToValue(json.readTree(q.get("breakdown").toString()),DynamicPricingEngine.Price.class),context.hasNonNull("appliedOffer")?context.path("appliedOffer"):null,assignmentMode,selectedHelperId);
  }catch(com.fasterxml.jackson.core.JsonProcessingException e){throw new IllegalStateException("Invalid stored quote snapshot",e);}
 }
 private void validateScheduledTime(Instant scheduledAt,Instant now){
  if(scheduledTimePolicy.enabled()){
   scheduledTimePolicy.validate(scheduledAt,now);
   return;
  }
  String horizonValue=env.getProperty("dynamic.booking.scheduling-horizon");
  Duration horizon=scheduledTimePolicy.schedulingHorizon();
  if(horizonValue!=null){
   try{horizon=Duration.parse(horizonValue);if(horizon.isNegative()||horizon.isZero())throw unavailable();}
   catch(DateTimeException|IllegalArgumentException e){throw unavailable();}
  }
  Instant latest;
  try{latest=now.plus(horizon);}catch(DateTimeException|ArithmeticException e){throw unavailable();}
  require(scheduledAt!=null&&scheduledAt.isAfter(now)&&!scheduledAt.isAfter(latest),"Invalid scheduled time");
 }
 private static BigDecimal serviceDuration(String model,JsonNode draft,JsonNode definition){
  JsonNode duration="HOURLY".equals(model)?draft.path("durationHours"):definition.path("executionDurationHours");
  if(!duration.isNumber()||duration.decimalValue().signum()<=0)throw new ApiException(HttpStatus.CONFLICT,"DIRECT_DURATION_UNAVAILABLE","The service has no valid execution duration for availability checks");
  return duration.decimalValue();
 }
}
