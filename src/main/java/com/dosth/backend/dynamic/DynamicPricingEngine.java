package com.dosth.backend.dynamic;
import com.fasterxml.jackson.databind.*;
import com.dosth.backend.common.exception.ApiException;
import com.dosth.backend.config.PaymentProperties;
import com.dosth.backend.repository.CustomerCatalogRepository;
import org.springframework.core.env.Environment;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import java.math.*;
import java.util.*;
import static com.dosth.backend.dynamic.ServiceConfigurationValidator.require;
@Service
public class DynamicPricingEngine {
 public record Line(String id,String type,String label,long amountMinor){}
 public record Price(String currency,long subtotalMinor,long feeMinor,long taxMinor,long discountMinor,long totalMinor,List<Line> lineItems){}
 private final ServiceConfigurationValidator validator;private final DynamicFieldValidation fields;private final CustomerCatalogRepository catalog;private final PaymentProperties payment;private final Environment environment;private final ObjectMapper json;
 public DynamicPricingEngine(ServiceConfigurationValidator validator,DynamicFieldValidation fields,CustomerCatalogRepository catalog,PaymentProperties payment,Environment environment,ObjectMapper json){this.validator=validator;this.fields=fields;this.catalog=catalog;this.payment=payment;this.environment=environment;this.json=json;}
 private ApiException disabled(){return new ApiException(HttpStatus.SERVICE_UNAVAILABLE,"DYNAMIC_PRICING_POLICY_UNAPPROVED","Dynamic pricing policy has not been approved");}
 public Price price(long category,String model,JsonNode definition,JsonNode draft){
  if(!environment.getProperty("dynamic.booking.pricing-approved",Boolean.class,false))throw disabled();
  validator.validate(model,definition);require(draft!=null&&draft.isObject(),"Booking draft required");fields.validate(definition.path("fields"),draft.path("fieldValues"));
  require(!draft.has("offerId"),"Offer integration is not enabled");
  String currency=definition.path("currency").asText();require(currency.equals(payment.getGateway().getCurrency()),"Unsupported currency");
  BigDecimal subtotal,feePercent,taxPercent;
  if(model.equals("HOURLY")){
   require(!draft.hasNonNull("quantity")&&!draft.hasNonNull("packageId"),"Unexpected pricing selection");
   var rate=catalog.getCategoryFormConfig(category).orElseThrow(()->new ApiException(HttpStatus.NOT_FOUND,"CATEGORY_NOT_FOUND","Category unavailable"));
   BigDecimal hours=selection(definition.path("duration"),draft.get("durationHours"));require(hours.compareTo(rate.minimumHours())>=0,"Duration is below the current approved minimum");
   subtotal=rate.hourlyRate().multiply(hours).setScale(2,RoundingMode.HALF_UP).movePointRight(2);feePercent=payment.getFee().getEstimatePercent();taxPercent=payment.getFee().getGstPercentOnFee();
  }else{
   if(!environment.getProperty("dynamic.booking.non-hourly-financial-approved",Boolean.class,false))throw disabled();
   String fee=environment.getProperty("dynamic.booking.non-hourly-fee-percent"),tax=environment.getProperty("dynamic.booking.non-hourly-gst-percent-on-fee");if(fee==null||tax==null)throw disabled();
   try{feePercent=new BigDecimal(fee);taxPercent=new BigDecimal(tax);}catch(NumberFormatException e){throw disabled();}
   require(!draft.hasNonNull("durationHours"),"Hourly duration is not accepted for this model");
   switch(model){
    case "FIXED" -> {require(!draft.hasNonNull("quantity")&&!draft.hasNonNull("packageId"),"Unexpected pricing selection");subtotal=definition.path("priceMinor").decimalValue();}
    case "QUANTITY" -> {require(!draft.hasNonNull("packageId"),"Unexpected package selection");subtotal=definition.path("unitPriceMinor").decimalValue().multiply(selection(definition.path("quantity"),draft.get("quantity"))).setScale(0,RoundingMode.HALF_UP);}
    case "PACKAGE" -> {require(!draft.hasNonNull("quantity")&&draft.path("packageId").isTextual(),"Package id required");JsonNode selected=null;for(JsonNode p:definition.path("packages"))if(p.path("id").asText().equals(draft.path("packageId").asText())&&p.path("active").asBoolean())selected=p;require(selected!=null,"Package is unavailable");subtotal=selected.path("priceMinor").decimalValue();}
    default -> throw new IllegalStateException("Validated pricing model unavailable");
   }
  }
  require(feePercent!=null&&taxPercent!=null&&feePercent.signum()>=0&&feePercent.compareTo(new BigDecimal("100"))<=0&&taxPercent.signum()>=0&&taxPercent.compareTo(new BigDecimal("100"))<=0,"Invalid approved fee policy");
  BigDecimal fee=subtotal.multiply(feePercent).divide(new BigDecimal("100"),0,RoundingMode.HALF_UP),tax=fee.multiply(taxPercent).divide(new BigDecimal("100"),0,RoundingMode.HALF_UP);
  long base=minor(subtotal),f=minor(fee),t=minor(tax),total=minor(subtotal.add(fee).add(tax));
  return new Price(currency,base,f,t,0,total,List.of(new Line("service","SERVICE","Service",base),new Line("platform_fee","PLATFORM_FEE","Platform fee",f),new Line("tax","TAX","Tax on platform fee",t)));
 }
 private long minor(BigDecimal value){require(value.signum()>=0&&value.compareTo(new BigDecimal("9007199254740991"))<=0,"Amount exceeds safe minor-unit range");try{return value.longValueExact();}catch(ArithmeticException e){throw new ApiException(HttpStatus.BAD_REQUEST,"INVALID_PRICE_PRECISION","Price must resolve to whole minor units");}}
 private BigDecimal selection(JsonNode constraint,JsonNode value){
  require(value!=null&&!value.isNull(),"Pricing selection required");var f=json.createObjectNode();f.put("id","selection");f.put("type","NUMBER");f.put("required",true);for(String k:List.of("minimum","maximum","step"))f.set(k,constraint.path(k));var values=json.createObjectNode();values.set("selection",value);return fields.validate(json.createArrayNode().add(f),values).path("selection").decimalValue();
 }
}
