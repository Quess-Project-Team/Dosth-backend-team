package com.dosth.backend.dynamic;
import com.dosth.backend.common.exception.ApiException;
import com.dosth.backend.service.CustomerBookingService;
import com.dosth.backend.dto.CustomerMobileDtos.CustomerBookingCreateRequest;
import com.fasterxml.jackson.databind.*;
import org.springframework.core.env.Environment;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;
import jakarta.validation.Validator;
import java.time.*;
import java.util.*;
import static com.dosth.backend.dynamic.ServiceConfigurationValidator.require;
@Service
public class BookingConfirmationService {
 public record Request(UUID quoteId,String idempotencyKey){}
 public record Result(long bookingId,String status,String quoteId,Instant createdAt,String assignmentMode,Long selectedHelperId){
  public Result(long bookingId,String status,String quoteId,Instant createdAt){this(bookingId,status,quoteId,createdAt,"AUTOMATIC",null);}
 }
 private final JdbcTemplate db;private final ObjectMapper json;private final Environment env;private final BookingQuoteService quotes;private final DynamicPricingEngine pricing;private final CustomerBookingService bookings;private final Validator validator;private final DynamicBookingClock time;private final NonHourlyBookingPlacement nonHourly;private final com.dosth.backend.promotions.OfferRedemption redemption;
 @org.springframework.beans.factory.annotation.Autowired(required=false)
 private DirectBookingEligibility directEligibility;
 public BookingConfirmationService(JdbcTemplate db,ObjectMapper json,Environment env,BookingQuoteService quotes,DynamicPricingEngine pricing,CustomerBookingService bookings,Validator validator,DynamicBookingClock time,NonHourlyBookingPlacement nonHourly,com.dosth.backend.promotions.OfferRedemption redemption){this.db=db;this.json=json;this.env=env;this.quotes=quotes;this.pricing=pricing;this.bookings=bookings;this.validator=validator;this.time=time;this.nonHourly=nonHourly;this.redemption=redemption;}
 private ApiException conflict(String code,String message){return new ApiException(HttpStatus.CONFLICT,code,message);}
 @Transactional(isolation=Isolation.READ_COMMITTED) public Result confirm(long customer,Request request){
  if(!env.getProperty("dynamic.booking.confirmation-policy-approved",Boolean.class,false))throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE,"CONFIRMATION_POLICY_UNAPPROVED","Confirmation policy not approved");
  require(request!=null&&request.quoteId()!=null&&request.idempotencyKey()!=null&&!request.idempotencyKey().isBlank()&&request.idempotencyKey().length()<=200,"Quote and bounded idempotency key required");
  if(db.queryForList("SELECT id FROM users WHERE id=? AND role='CUSTOMER' AND status='ACTIVE' FOR SHARE",Long.class,customer).isEmpty())throw new ApiException(HttpStatus.FORBIDDEN,"ACTIVE_CUSTOMER_REQUIRED","Active Customer required");
  db.queryForList("SELECT pg_advisory_xact_lock(hashtextextended(?,0))","dynamic-confirm:"+customer+":"+request.idempotencyKey());
  var receipts=db.queryForList("SELECT quote_id,response_snapshot FROM dynamic_booking_confirmations WHERE customer_id=? AND idempotency_key=?",customer,request.idempotencyKey());
  if(!receipts.isEmpty()){
   if(!receipts.getFirst().get("quote_id").equals(request.quoteId()))throw conflict("IDEMPOTENCY_KEY_CONFLICT","Idempotency key already belongs to another quote");
   try{return json.readValue(receipts.getFirst().get("response_snapshot").toString(),Result.class);}catch(com.fasterxml.jackson.core.JsonProcessingException e){throw new IllegalStateException("Invalid confirmation receipt",e);}
  }
  var initial=db.queryForList("SELECT configuration_id,context_snapshot,pricing_model FROM dynamic_booking_quotes WHERE id=? AND customer_id=?",request.quoteId(),customer);if(initial.isEmpty())throw new ApiException(HttpStatus.NOT_FOUND,"QUOTE_NOT_FOUND","Quote not found");
  try{
   JsonNode context=json.readTree(initial.getFirst().get("context_snapshot").toString()),draft=context.path("bookingDraft");long category=draft.path("categoryId").asLong(),task=draft.path("taskId").asLong();
   if("DIRECT".equalsIgnoreCase(context.path("assignmentMode").asText("AUTOMATIC"))&&directEligibility!=null
     &&context.path("selectedHelperId").canConvertToLong()&&context.path("selectedHelperId").isIntegralNumber()){
    directEligibility.lockHelperBeforeCategoryLocks(context.path("selectedHelperId").asLong());
   }
   db.queryForList("SELECT id FROM categories WHERE id=? FOR SHARE",category);db.queryForList("SELECT id FROM tasks WHERE id=? AND category_id=? FOR SHARE",task,category);
   Object configurationId=initial.getFirst().get("configuration_id");
   if(configurationId!=null)db.queryForList("SELECT id FROM service_configurations WHERE id=? FOR SHARE",configurationId);
   redemption.lock(context,initial.getFirst().get("pricing_model").toString());
   var row=db.queryForList("SELECT * FROM dynamic_booking_quotes WHERE id=? AND customer_id=? FOR UPDATE",request.quoteId(),customer).getFirst();
   BookingQuoteService.Quote quote;
   try{quote=quotes.read(customer,request.quoteId());}
   catch(ApiException error){
    if("SCHEDULED_TIME_TOO_SOON".equals(error.getCode())||"SCHEDULED_TIME_TOO_FAR".equals(error.getCode()))
     throw conflict("QUOTE_STALE","Scheduled time is no longer within the booking window; request a fresh quote");
    throw error;
   }
   JsonNode definition=json.readTree(row.get("configuration_snapshot").toString());var current=pricing.price(category,quote.pricingModel(),definition,draft);
   var expectedPrice=context.hasNonNull("offerSnapshot")?json.treeToValue(context.path("offerSnapshot").path("baseBreakdown"),DynamicPricingEngine.Price.class):quote.breakdown();
   if(!current.equals(expectedPrice))throw conflict("QUOTE_STALE","Financial policy changed; request a fresh quote");
   Instant scheduled=context.path("scheduledAt").isTextual()?Instant.parse(context.path("scheduledAt").asText()):null;
   com.dosth.backend.dto.CustomerMobileDtos.CustomerBookingDetailResponse booking;
   if(quote.pricingModel().equals("HOURLY")){
   var create=new CustomerBookingCreateRequest(category,List.of(task),context.path("addressText").asText(),context.path("latitude").decimalValue(),context.path("longitude").decimalValue(),scheduled==null?null:scheduled.atOffset(ZoneOffset.UTC),draft.path("durationHours").decimalValue(),null);
   if(!validator.validate(create).isEmpty())throw conflict("QUOTE_CONTEXT_UNSUPPORTED","Quote context is incompatible with the existing booking lifecycle");
   booking="DIRECT".equals(quote.assignmentMode())&&"SCHEDULED".equals(quote.bookingMode())
     ?bookings.createDirectScheduledBooking(customer,create)
     :bookings.createBooking(customer,create);
   if(context.hasNonNull("offerSnapshot")){
    if(booking.estimateAmount().movePointRight(2).longValueExact()!=expectedPrice.totalMinor())throw conflict("QUOTE_STALE","Booking price changed; request a fresh quote");
    db.update("UPDATE bookings SET estimate_amount=? WHERE id=?",java.math.BigDecimal.valueOf(quote.breakdown().totalMinor(),2),booking.id());booking=bookings.getBookingDetails(customer,booking.id());
   }
   }else booking=nonHourly.create(customer,quote,context,definition);
   if("DIRECT".equals(quote.assignmentMode())){
    int pinned=db.update("UPDATE bookings SET assignment_mode='DIRECT',selected_helper_id=? WHERE id=? AND assignment_mode='AUTOMATIC' AND selected_helper_id IS NULL AND helper_id IS NULL AND status='SEARCHING'",quote.selectedHelperId(),booking.id());
    if(pinned!=1)throw conflict("DIRECT_ASSIGNMENT_RACE","The booking could not preserve the quoted helper selection");
    bookings.requestDirectDispatch(booking.id());
   }
   if(booking.estimateAmount().movePointRight(2).longValueExact()!=quote.breakdown().totalMinor())throw conflict("QUOTE_STALE","Booking price changed; request a fresh quote");
   var pinned=json.readTree(row.get("rate_snapshot").toString());var stored=db.queryForMap("SELECT hourly_rate_snapshot,minimum_hours_snapshot,commission_percent_snapshot FROM bookings WHERE id=?",booking.id());
   for(var entry:Map.of("hourlyRate","hourly_rate_snapshot","minimumHours","minimum_hours_snapshot","commissionPercent","commission_percent_snapshot").entrySet())if(pinned.path(entry.getKey()).decimalValue().compareTo((java.math.BigDecimal)stored.get(entry.getValue()))!=0)throw conflict("QUOTE_STALE","Booking rate snapshot changed; request a fresh quote");
   if(!time.now().isBefore(quote.expiresAt()))throw new ApiException(HttpStatus.GONE,"QUOTE_EXPIRED","Quote expired before confirmation completed");
   Result result=new Result(booking.id(),booking.status(),request.quoteId().toString(),booking.createdAt().toInstant(),quote.assignmentMode(),quote.selectedHelperId());
   var snapshot=json.createObjectNode();for(String key:List.of("context_snapshot","configuration_snapshot","rate_snapshot","breakdown"))snapshot.set(key,json.readTree(row.get(key).toString()));
   if(!quote.pricingModel().equals("HOURLY")||context.hasNonNull("offerSnapshot")){
    var policy=snapshot.putObject("lifecyclePolicy");policy.put("commissionBasis","QUOTED_TOTAL");policy.set("commissionPercent",json.readTree(row.get("rate_snapshot").toString()).path("commissionPercent"));policy.put("overtime","DISABLED");policy.put("cancellation","PRE_SERVICE_NO_CHARGE");policy.put("refund","MANUAL_REVIEW");
   }
   int consumed=db.update("UPDATE dynamic_booking_quotes SET state='CONSUMED',booking_id=? WHERE id=? AND customer_id=? AND state='OPEN'",booking.id(),request.quoteId(),customer);if(consumed!=1)throw conflict("QUOTE_UNAVAILABLE","Quote already consumed");
   db.update("INSERT INTO dynamic_booking_confirmations(customer_id,idempotency_key,quote_id,booking_id,response_snapshot,financial_snapshot) VALUES (?,?,?,?,?::jsonb,?::jsonb)",customer,request.idempotencyKey(),request.quoteId(),booking.id(),json.writeValueAsString(result),snapshot.toString());redemption.consume(customer,request.quoteId(),booking.id(),context,quote.breakdown().discountMinor());return result;
  }catch(com.fasterxml.jackson.core.JsonProcessingException e){throw new IllegalStateException("Invalid quote snapshot",e);}
 }
}
