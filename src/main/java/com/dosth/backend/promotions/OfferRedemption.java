package com.dosth.backend.promotions;
import com.dosth.backend.common.exception.ApiException;
import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.core.env.Environment;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;
import java.time.Instant;
import java.util.UUID;

@Service
public class OfferRedemption {
 private final JdbcTemplate db;private final Environment env;
 public OfferRedemption(JdbcTemplate db,Environment env){this.db=db;this.env=env;}
 private ApiException unavailable(){return new ApiException(HttpStatus.CONFLICT,"OFFER_REDEMPTION_UNAVAILABLE","Offer changed or redemption limit reached; request a fresh quote");}
 @Transactional(propagation=Propagation.MANDATORY) public void lock(JsonNode context,String model){
  if(!context.hasNonNull("offerSnapshot"))return;
  if(!env.getProperty("dynamic.promotions.redemption-approved",Boolean.class,false)||!env.getProperty("dynamic.promotions.financial-integration-approved",Boolean.class,false)
   ||!"MANUAL_REVIEW".equals(env.getProperty("dynamic.promotions.refund-policy"))||!"NONE".equals(env.getProperty("dynamic.promotions.redemption-restoration-policy"))||!"DISABLED".equals(env.getProperty("dynamic.promotions.overtime-policy"))
   ||model.equals("HOURLY")&&!"QUOTED_DURATION".equals(env.getProperty("dynamic.promotions.hourly-billing-policy")))throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE,"PROMOTIONAL_CONFIRMATION_UNAVAILABLE","Discount redemption and financial finalization are not enabled");
  UUID offer=UUID.fromString(context.path("offerSnapshot").path("offerId").asText());if(db.queryForList("SELECT id FROM booking_offers WHERE id=? FOR UPDATE",offer).isEmpty())throw unavailable();
 }
 @Transactional(propagation=Propagation.MANDATORY) public void consume(long customer,UUID quote,long booking,JsonNode context,long discount){
  if(!context.hasNonNull("offerSnapshot"))return;JsonNode snapshot=context.path("offerSnapshot");UUID offer=UUID.fromString(snapshot.path("offerId").asText());
  var rows=db.queryForList("SELECT o.active,o.current_version_id,v.global_limit,v.per_customer_limit,v.starts_at,v.ends_at FROM booking_offers o JOIN booking_offer_versions v ON v.id=o.current_version_id WHERE o.id=? FOR UPDATE OF o",offer);if(rows.isEmpty())throw unavailable();var row=rows.getFirst();Instant now=Instant.now();
  if(!Boolean.TRUE.equals(row.get("active"))||((Number)row.get("current_version_id")).longValue()!=snapshot.path("offerVersionId").asLong()||row.get("starts_at")!=null&&((java.sql.Timestamp)row.get("starts_at")).toInstant().isAfter(now)||row.get("ends_at")!=null&&!((java.sql.Timestamp)row.get("ends_at")).toInstant().isAfter(now))throw unavailable();
  long total=db.queryForObject("SELECT count(*) FROM booking_offer_redemptions WHERE offer_id=? AND state='CONSUMED'",Long.class,offer),own=db.queryForObject("SELECT count(*) FROM booking_offer_redemptions WHERE offer_id=? AND customer_id=? AND state='CONSUMED'",Long.class,offer,customer);
  if(row.get("global_limit")!=null&&total>=((Number)row.get("global_limit")).longValue()||row.get("per_customer_limit")!=null&&own>=((Number)row.get("per_customer_limit")).longValue())throw unavailable();
  db.update("INSERT INTO booking_offer_redemptions(offer_id,offer_version_id,customer_id,quote_id,booking_id,discount_minor,snapshot) VALUES (?,?,?,?,?,?,?::jsonb)",offer,snapshot.path("offerVersionId").asLong(),customer,quote,booking,discount,snapshot.toString());
 }
}
