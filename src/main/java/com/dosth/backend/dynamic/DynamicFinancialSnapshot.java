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
  if(!Boolean.TRUE.equals(db.queryForObject("SELECT to_regclass('dynamic_booking_confirmations') IS NOT NULL",Boolean.class)))return Optional.empty();
  var rows=db.queryForList("SELECT c.financial_snapshot,q.pricing_model FROM dynamic_booking_confirmations c JOIN dynamic_booking_quotes q ON q.id=c.quote_id WHERE c.booking_id=?",booking);
  if(rows.isEmpty()||"HOURLY".equals(rows.getFirst().get("pricing_model")))return Optional.empty();
  try{return Optional.of(json.readTree(rows.getFirst().get("financial_snapshot").toString()));}catch(com.fasterxml.jackson.core.JsonProcessingException e){throw new IllegalStateException("Invalid immutable financial snapshot",e);}
 }
 public void requireHourlyOvertime(long booking){if(receipt(booking).isPresent())throw new ApiException(HttpStatus.CONFLICT,"NON_HOURLY_OVERTIME_DISABLED","Non-hourly overtime requires a separately approved quote");}
 public Optional<BillingRecordDto> bill(long booking,int actualMinutes,BigDecimal hourlyRate,BigDecimal minimumHours,BigDecimal commission){
  return receipt(booking).map(snapshot->{
   JsonNode policy=snapshot.path("lifecyclePolicy"),price=snapshot.path("breakdown");
   if(!"QUOTED_TOTAL".equals(policy.path("commissionBasis").asText())||price.path("discountMinor").asLong()!=0)throw new ApiException(HttpStatus.CONFLICT,"DYNAMIC_BILL_REVIEW_REQUIRED","Financial snapshot requires reconciliation");
   BigDecimal total=BigDecimal.valueOf(price.path("totalMinor").longValue(),2);
   BigDecimal percent=policy.path("commissionPercent").decimalValue();
   if(percent.compareTo(commission)!=0)throw new ApiException(HttpStatus.CONFLICT,"DYNAMIC_BILL_REVIEW_REQUIRED","Commission snapshot changed");
   return new BillingRecordDto(null,booking,actualMinutes,0,hourlyRate,minimumHours,BigDecimal.valueOf(price.path("subtotalMinor").longValue(),2),percent,total.multiply(percent).divide(new BigDecimal("100"),2,RoundingMode.HALF_UP),total,Instant.now());
  });
 }
}
