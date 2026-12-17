package com.dosth.backend.promotions;
import com.dosth.backend.common.exception.ApiException;
import com.dosth.backend.dynamic.*;
import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.springframework.core.env.Environment;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import java.math.*;
import java.util.*;
import static com.dosth.backend.promotions.BannerService.require;

/** Approved quote-only discount calculation. Redemption and financial finalization have separate gates. */
@Service
public class PromotionalDiscounts {
 public record Selection(DynamicPricingEngine.Price price,ObjectNode applied,ObjectNode snapshot){}
 private final Environment env;private final ObjectMapper json;private final OfferManagement offers;private final OfferEligibility eligibility;
 public PromotionalDiscounts(Environment env,ObjectMapper json,OfferManagement offers,OfferEligibility eligibility){this.env=env;this.json=json;this.offers=offers;this.eligibility=eligibility;}
 private ApiException disabled(){return new ApiException(HttpStatus.SERVICE_UNAVAILABLE,"PROMOTIONAL_POLICY_UNAPPROVED","Explicit promotional quote and funding policies required");}
 private void policy(){
  if(!env.getProperty("dynamic.promotions.quote-discounts-approved",Boolean.class,false)
   ||!"SERVICE_SUBTOTAL".equals(env.getProperty("dynamic.promotions.discount-basis"))
   ||!"UNCHANGED_PRE_DISCOUNT".equals(env.getProperty("dynamic.promotions.tax-policy"))
   ||!"PLATFORM_COMMISSION_ONLY".equals(env.getProperty("dynamic.promotions.funding-policy"))
   ||!"HALF_UP".equals(env.getProperty("dynamic.promotions.rounding")))throw disabled();
 }
 public Selection apply(long customer,String requested,BookingQuoteService.Request context,String model,JsonNode draft,DynamicPricingEngine.Price base,BigDecimal commissionPercent){
  policy();UUID id;try{id=UUID.fromString(requested);require(id.toString().equals(requested),"Canonical offer identifier required");}catch(IllegalArgumentException e){throw new ApiException(HttpStatus.BAD_REQUEST,"INVALID_OFFER","Invalid offer identifier");}
  var row=offers.row(id);if(!Boolean.TRUE.equals(row.get("active")))throw new ApiException(HttpStatus.CONFLICT,"OFFER_UNAVAILABLE","Offer is inactive");
  var decision=eligibility.decide(customer,row,new OfferEligibility.Context(draft.path("categoryId").asLong(),draft.path("taskId").asLong(),context.bookingMode(),context.scheduledAt(),null),model,draft,base);
  if(!decision.status().equals("ELIGIBLE"))throw new ApiException(HttpStatus.CONFLICT,"OFFER_INELIGIBLE",decision.reason()==null?"Offer eligibility unknown":decision.reason());
  long discount;
  if(row.get("discount_type").equals("PERCENTAGE"))discount=BigDecimal.valueOf(base.subtotalMinor()).multiply((BigDecimal)row.get("percentage")).divide(new BigDecimal("100"),0,RoundingMode.HALF_UP).longValueExact();else discount=((Number)row.get("amount_minor")).longValue();
  if(row.get("maximum_discount_minor")!=null)discount=Math.min(discount,((Number)row.get("maximum_discount_minor")).longValue());discount=Math.min(discount,base.subtotalMinor());
  if(discount<=0||discount>=base.totalMinor())throw new ApiException(HttpStatus.CONFLICT,"OFFER_NO_PAYABLE_AMOUNT","Offer does not produce a supported payable amount");
  long grossCommission=BigDecimal.valueOf(base.totalMinor()).multiply(commissionPercent).divide(new BigDecimal("100"),0,RoundingMode.HALF_UP).longValueExact();
  if(discount>grossCommission)throw new ApiException(HttpStatus.CONFLICT,"OFFER_FUNDING_UNSUPPORTED","Discount exceeds approved platform commission funding; no Helper earnings are reduced");
  var lines=new ArrayList<>(base.lineItems());lines.add(new DynamicPricingEngine.Line("offer_discount","DISCOUNT","Promotional discount",discount));var price=new DynamicPricingEngine.Price(base.currency(),base.subtotalMinor(),base.feeMinor(),base.taxMinor(),discount,base.totalMinor()-discount,List.copyOf(lines));
  var applied=json.createObjectNode().put("id",id.toString()).put("title",row.get("title").toString()).put("description",(String)row.get("description")).put("discountMinor",discount);
  var snapshot=json.createObjectNode().put("offerId",id.toString()).put("offerVersionId",((Number)row.get("id")).longValue()).put("fundingPolicy","PLATFORM_COMMISSION_ONLY").put("discountBasis","SERVICE_SUBTOTAL").put("taxPolicy","UNCHANGED_PRE_DISCOUNT").put("rounding","HALF_UP").put("grossCommissionMinor",grossCommission).put("netCommissionMinor",grossCommission-discount);snapshot.set("baseBreakdown",json.valueToTree(base));snapshot.set("appliedOffer",applied);return new Selection(price,canonical(applied),canonical(snapshot));
 }
 private ObjectNode canonical(ObjectNode node){try{return (ObjectNode)json.readTree(node.toString());}catch(com.fasterxml.jackson.core.JsonProcessingException e){throw new IllegalStateException("Cannot normalize offer snapshot",e);}}
 public void verify(long customer,JsonNode saved,BookingQuoteService.Request context,String model,JsonNode draft,BigDecimal commission){
  try{var base=json.treeToValue(saved.path("baseBreakdown"),DynamicPricingEngine.Price.class);var current=apply(customer,saved.path("offerId").asText(),context,model,draft,base,commission);if(!current.snapshot().equals(saved))throw new ApiException(HttpStatus.CONFLICT,"OFFER_STALE","Offer changed; request a fresh quote");}catch(com.fasterxml.jackson.core.JsonProcessingException e){throw new IllegalStateException("Invalid offer snapshot",e);}
 }
}
