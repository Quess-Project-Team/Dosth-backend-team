package com.dosth.backend.dynamic;

import com.dosth.backend.common.exception.ApiException;
import com.dosth.backend.dto.BillingRecordDto;
import com.fasterxml.jackson.databind.*;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import java.math.*;
import java.time.Instant;
import java.util.Optional;

/** Immutable confirmation receipts, not mutable catalog prices, drive non-hourly bills. */
@Component
public class DynamicFinancialSnapshot {
 private final JdbcTemplate db;private final ObjectMapper json;
 public DynamicFinancialSnapshot(JdbcTemplate db,ObjectMapper json){this.db=db;this.json=json;}
 private Optional<JsonNode> receipt(long booking){
  // Legacy migration test schemas intentionally stop before the dynamic tables exist.
  if(!Boolean.TRUE.equals(db.queryForObject("SELECT to_regclass(quote_ident(current_schema())||'.dynamic_booking_confirmations') IS NOT NULL",Boolean.class)))return Optional.empty();
  var rows=db.queryForList("SELECT c.financial_snapshot,q.pricing_model FROM dynamic_booking_confirmations c JOIN dynamic_booking_quotes q ON q.id=c.quote_id WHERE c.booking_id=?",booking);
  if(rows.isEmpty())return Optional.empty();
  try{var snapshot=json.readTree(rows.getFirst().get("financial_snapshot").toString());if("HOURLY".equals(rows.getFirst().get("pricing_model"))&&!snapshot.path("context_snapshot").hasNonNull("offerSnapshot"))return Optional.empty();return Optional.of(snapshot);}catch(com.fasterxml.jackson.core.JsonProcessingException e){throw new IllegalStateException("Invalid immutable financial snapshot",e);}
 }
 public void requireHourlyOvertime(long booking){if(receipt(booking).isPresent())throw new ApiException(HttpStatus.CONFLICT,"FIXED_QUOTE_OVERTIME_DISABLED","Fixed-price overtime requires a separately approved quote");}
 public Optional<BillingRecordDto> bill(long booking,int actualMinutes,BigDecimal hourlyRate,BigDecimal minimumHours,BigDecimal commission){
  return receipt(booking).map(snapshot->{
   JsonNode policy=snapshot.path("lifecyclePolicy"),price=snapshot.path("breakdown");
   if(!"QUOTED_TOTAL".equals(policy.path("commissionBasis").asText()))throw new ApiException(HttpStatus.CONFLICT,"DYNAMIC_BILL_REVIEW_REQUIRED","Financial snapshot requires reconciliation");
   BigDecimal total=BigDecimal.valueOf(price.path("totalMinor").longValue(),2);
   BigDecimal percent=policy.path("commissionPercent").decimalValue();
   if(percent.compareTo(commission)!=0)throw new ApiException(HttpStatus.CONFLICT,"DYNAMIC_BILL_REVIEW_REQUIRED","Commission snapshot changed");
   return new BillingRecordDto(null,booking,actualMinutes,0,hourlyRate,minimumHours,BigDecimal.valueOf(price.path("subtotalMinor").longValue(),2),percent,price.path("discountMinor").asLong()>0?netCommission(snapshot):total.multiply(percent).divide(new BigDecimal("100"),2,RoundingMode.HALF_UP),total,Instant.now());
  });
 }
 private ApiException review(){return new ApiException(HttpStatus.CONFLICT,"PROMOTIONAL_FINANCIAL_REVIEW_REQUIRED","Captured discount funding or gateway costs require reconciliation");}
 private BigDecimal netCommission(JsonNode snapshot){
  JsonNode offer=snapshot.path("context_snapshot").path("offerSnapshot"),base=offer.path("baseBreakdown"),price=snapshot.path("breakdown");long discount=price.path("discountMinor").asLong(),gross=offer.path("grossCommissionMinor").asLong(-1),net=offer.path("netCommissionMinor").asLong(-1);
  if(!"PLATFORM_COMMISSION_ONLY".equals(offer.path("fundingPolicy").asText())||discount<=0||net<0||gross-net!=discount||base.path("totalMinor").asLong()!=price.path("totalMinor").asLong()+discount)throw review();
  for(String key:java.util.List.of("subtotalMinor","feeMinor","taxMinor"))if(base.path(key).asLong()!=price.path(key).asLong())throw review();
  long expected=BigDecimal.valueOf(base.path("totalMinor").asLong()).multiply(snapshot.path("rate_snapshot").path("commissionPercent").decimalValue()).divide(new BigDecimal("100"),0,RoundingMode.HALF_UP).longValueExact();if(expected!=gross)throw review();
  return BigDecimal.valueOf(net,2);
 }
 /** Only captured platform-funded discounts change the split. Legacy and undiscounted rows are returned intact. */
 public com.dosth.backend.service.PaymentSplitCalculator.PaymentSplit adjustSplit(long booking,com.dosth.backend.service.PaymentSplitCalculator.PaymentSplit original){
  var captured=receipt(booking);if(captured.isEmpty()||captured.get().path("breakdown").path("discountMinor").asLong()==0)return original;var snapshot=captured.get();BigDecimal net=netCommission(snapshot),total=BigDecimal.valueOf(snapshot.path("breakdown").path("totalMinor").asLong(),2);if(total.compareTo(original.total())!=0)throw review();
  BigDecimal helper=total.subtract(net).subtract(original.gatewayFee()).subtract(original.gatewayTax());if(helper.signum()<0||original.gatewayFee().signum()<0||original.gatewayTax().signum()<0)throw review();
  return new com.dosth.backend.service.PaymentSplitCalculator.PaymentSplit(total,net,original.gatewayFee(),original.gatewayTax(),helper,original.feeSource());
 }
}
