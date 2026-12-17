package com.dosth.backend.catalog;
import com.dosth.backend.dynamic.*;
import com.dosth.backend.promotions.*;
import com.dosth.backend.admin.AdminTestSupport;
import com.dosth.backend.service.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.TestPropertySource;
import java.math.BigDecimal;
import java.util.UUID;
import static org.assertj.core.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** Mock gateway and synthetic policies only. No production payment or business approval is inferred. */
@TestPropertySource(properties={"helper.workflows.enabled=true","helper.workflows.policy-approved=true","helper.workflows.automatic-dispatch=true","helper.workflows.radius-meters=5000","helper.workflows.radius-expansion=2","helper.workflows.batch-size=10","helper.workflows.max-attempts=3","helper.workflows.offer-timeout=60s","helper.workflows.travel-buffer=15m","helper.workflows.scheduled-lead-time=24h","helper.workflows.overtime-timeout=5m","spring.rabbitmq.listener.simple.auto-startup=false","dynamic.booking.quote-policy-approved=true","dynamic.booking.quote-ttl=PT5M","dynamic.booking.pricing-approved=true","dynamic.booking.confirmation-policy-approved=true","dynamic.booking.non-hourly-financial-approved=true","dynamic.booking.non-hourly-fee-percent=2","dynamic.booking.non-hourly-gst-percent-on-fee=18","dynamic.booking.non-hourly-lifecycle-approved=true","dynamic.booking.non-hourly-commission-basis=QUOTED_TOTAL","dynamic.booking.non-hourly-overtime-policy=DISABLED","dynamic.booking.non-hourly-cancellation-policy=PRE_SERVICE_NO_CHARGE","dynamic.booking.non-hourly-refund-policy=MANUAL_REVIEW","dynamic.promotions.quote-discounts-approved=true","dynamic.promotions.discount-basis=SERVICE_SUBTOTAL","dynamic.promotions.tax-policy=UNCHANGED_PRE_DISCOUNT","dynamic.promotions.funding-policy=PLATFORM_COMMISSION_ONLY","dynamic.promotions.rounding=HALF_UP","dynamic.promotions.redemption-approved=true","dynamic.promotions.financial-integration-approved=true","dynamic.promotions.refund-policy=MANUAL_REVIEW","dynamic.promotions.redemption-restoration-policy=NONE","dynamic.promotions.overtime-policy=DISABLED","dynamic.promotions.hourly-billing-policy=QUOTED_DURATION"})
class DiscountedPaymentIntegrationTest extends CatalogApiTestSupport {
 @Autowired ServiceConfigurationManagement configs;@Autowired OfferManagement offers;@Autowired BookingQuoteService quotes;@Autowired BookingConfirmationService confirmations;@Autowired BillService bills;@Autowired PaymentService payments;@Autowired com.dosth.backend.config.PaymentProperties paymentPolicy;@Autowired CustomerBookingService bookings;@Autowired com.dosth.backend.repository.HelperBookingRepository helperBookings;@Autowired HelperBookingReadSupport helperReads;
 @ParameterizedTest @ValueSource(strings={"HOURLY","FIXED","QUANTITY","PACKAGE"})
 void capturedDiscountFundsPlatformCommissionAndPreservesHelperLedger(String model) throws Exception {
  long c=category(true),t=task(c,true);String pricing=switch(model){case "HOURLY"->"\"duration\":{\"minimum\":1,\"maximum\":4,\"step\":0.5,\"defaultValue\":1,\"unitLabel\":\"hours\"}";case "FIXED"->"\"priceMinor\":10001";case "QUANTITY"->"\"unitPriceMinor\":4000,\"quantity\":{\"minimum\":0.5,\"maximum\":10,\"step\":0.5,\"defaultValue\":1,\"unitLabel\":\"items\"}";default->"\"packages\":[{\"id\":\"deep\",\"name\":\"Deep clean\",\"active\":true,\"priceMinor\":99999}]";};
  configs.draft(admin,c,t,new ServiceConfigurationManagement.Draft(model,json.readTree("{\"currency\":\"INR\",\"fields\":[],"+pricing+(model.equals("HOURLY")?"":",\"executionDurationHours\":2")+"}"),true,false,null,null,0));long revision=db.queryForObject("SELECT r.id FROM service_configuration_revisions r JOIN service_configurations s ON s.id=r.configuration_id WHERE s.task_id=?",Long.class,t);configs.publish(admin,c,t,revision,1);
  UUID offer=UUID.fromString(offers.save(admin,null,json.readTree("{\"title\":\"Financial synthetic\",\"active\":true,\"discount\":{\"type\":\"FIXED_AMOUNT\",\"amountMinor\":100,\"currency\":\"INR\"}}")).path("id").asText());long customer=AdminTestSupport.createCustomerUser(db,"ACTIVE"),helper=AdminTestSupport.createHelperUser(db,"APPROVED");var draft=json.createObjectNode().put("categoryId",c).put("taskId",t).put("schemaVersion",1);draft.putObject("fieldValues");switch(model){case "HOURLY"->draft.put("durationHours",1);case "QUANTITY"->draft.put("quantity",1.5);case "PACKAGE"->draft.put("packageId","deep");}
  var quote=quotes.create(customer,new BookingQuoteService.Request(draft,"INSTANT","Synthetic financial address",new BigDecimal("20"),new BigDecimal("85"),null,offer.toString()));var result=confirmations.confirm(customer,new BookingConfirmationService.Request(UUID.fromString(quote.quoteId()),"financial"));db.update("UPDATE bookings SET status='COMPLETED',helper_id=? WHERE id=?",helper,result.bookingId());db.update("INSERT INTO job_sessions(booking_id,started_at,ended_at) VALUES (?,now()-interval '1 hour',now())",result.bookingId());var bill=bills.finalizeTrackedBill(result.bookingId());assertThat(bill.totalAmount()).isEqualByComparingTo(BigDecimal.valueOf(quote.breakdown().totalMinor(),2));
  configs.deactivate(admin,c,t,2);var customerDetails=bookings.getBookingDetails(customer,result.bookingId());var helperDetails=helperBookings.find(result.bookingId(),false);assertThat(customerDetails.dynamicPricing().path("pricingModel").asText()).isEqualTo(model);assertThat(helperDetails.dynamicPricing()).isEqualTo(customerDetails.dynamicPricing());assertThat(customerDetails.dynamicPricing().path("breakdown").path("totalMinor").asLong()).isEqualTo(quote.breakdown().totalMinor());assertThat(bookings.listBookings(customer,"HISTORY",0,10).content().getFirst().dynamicPricing()).isEqualTo(customerDetails.dynamicPricing());assertThat(helperReads.estimate(result.bookingId()).grossAmount()).isEqualByComparingTo(bill.totalAmount());
  String historyPath="/api/v1/bookings/"+result.bookingId();

  String ownerToken=AdminTestSupport.generateToken(encoder,issuer,appAudience,customer,"CUSTOMER");
  String helperToken=AdminTestSupport.generateToken(encoder,issuer,appAudience,helper,"HELPER");

  long unrelatedCustomer=AdminTestSupport.createCustomerUser(db,"ACTIVE");
  long unrelatedHelper=AdminTestSupport.createHelperUser(db,"APPROVED");

  String unrelatedCustomerToken=AdminTestSupport.generateToken(encoder,issuer,appAudience,unrelatedCustomer,"CUSTOMER");
  String unrelatedHelperToken=AdminTestSupport.generateToken(encoder,issuer,appAudience,unrelatedHelper,"HELPER");

  api.perform(get(historyPath))
     .andExpect(status().isUnauthorized());

  for(String authorizedToken:java.util.List.of(ownerToken,helperToken)){
   var response=api.perform(get(historyPath)
      .header("Authorization","Bearer "+authorizedToken))
      .andExpect(status().isOk())
      .andReturn().getResponse();

   var body=json.readTree(response.getContentAsString());
   var pricingPayload=body.path("dynamic_pricing");

   assertThat(pricingPayload.isObject()).isTrue();
   assertThat(pricingPayload.path("pricingModel").asText()).isEqualTo(model);
   assertThat(pricingPayload.path("quoteId").asText()).isEqualTo(quote.quoteId());
   assertThat(pricingPayload.path("breakdown").path("totalMinor").asLong())
      .isEqualTo(quote.breakdown().totalMinor());

   assertThat(pricingPayload.path("configurationSnapshot").has("priceMinor")).isFalse();
   assertThat(pricingPayload.path("configurationSnapshot").has("unitPriceMinor")).isFalse();
  }

  for(String unauthorizedToken:java.util.List.of(unrelatedCustomerToken,unrelatedHelperToken)){
   int responseStatus=api.perform(get(historyPath).header("Authorization","Bearer "+unauthorizedToken))
      .andReturn().getResponse().getStatus();
   assertThat(responseStatus).isIn(403,404);
  }

  var publicConfig=customerDetails.dynamicPricing().path("configurationSnapshot");

  assertThat(publicConfig.isObject()).isTrue();
  assertThat(publicConfig.has("priceMinor")).isFalse();
  assertThat(publicConfig.has("unitPriceMinor")).isFalse();
  assertThat(publicConfig.has("hourlyRateMinor")).isFalse();

  if(model.equals("PACKAGE")){
   assertThat(publicConfig.path("packages").size()).isEqualTo(1);
   assertThat(publicConfig.path("packages").get(0).path("id").asText()).isEqualTo("deep");
   assertThat(publicConfig.path("packages").get(0).has("priceMinor")).isFalse();
  }

  System.out.println("R23_MOBILE_QUOTE="+json.writeValueAsString(quote));System.out.println("R23_MOBILE_BOOKING_PRICING="+customerDetails.dynamicPricing());
  var snapshot=json.readTree(db.queryForObject("SELECT financial_snapshot::text FROM dynamic_booking_confirmations WHERE booking_id=?",String.class,result.bookingId()));var captured=snapshot.path("context_snapshot").path("offerSnapshot");BigDecimal commission=BigDecimal.valueOf(captured.path("netCommissionMinor").asLong(),2);
  String bearer=AdminTestSupport.generateToken(encoder,issuer,appAudience,customer,"CUSTOMER");api.perform(get("/api/v1/bookings/"+result.bookingId()+"/bill").header("Authorization","Bearer "+bearer)).andExpect(status().isOk()).andExpect(jsonPath("$.split.commission").value(commission.doubleValue()));
  var order=payments.createOrder(customer,result.bookingId());assertThat(order.amountPaise()).isEqualTo(quote.breakdown().totalMinor());var entity=json.createObjectNode().put("id","pay_synthetic_"+UUID.randomUUID()).put("order_id",order.orderId()).put("amount",order.amountPaise()).put("currency","INR").put("status","captured").put("method","upi").put("fee",0).put("tax",0);var payload=json.createObjectNode().put("event","payment.captured");payload.putObject("payload").putObject("payment").set("entity",entity);byte[] raw=json.writeValueAsBytes(payload);var mac=javax.crypto.Mac.getInstance("HmacSHA256");mac.init(new javax.crypto.spec.SecretKeySpec(paymentPolicy.getMock().getWebhookSecret().getBytes(java.nio.charset.StandardCharsets.UTF_8),"HmacSHA256"));String signature=java.util.HexFormat.of().formatHex(mac.doFinal(raw)),event="evt_synthetic_"+UUID.randomUUID();
  for(int i=0;i<2;i++)api.perform(post("/api/v1/payments/webhook").contentType(org.springframework.http.MediaType.APPLICATION_JSON).header("X-Razorpay-Signature",signature).header("X-Razorpay-Event-Id",event).content(raw)).andExpect(status().isOk());assertThat(db.queryForObject("SELECT status::text FROM payments WHERE id=?",String.class,order.paymentId())).isEqualTo("SUCCESS");assertThat(db.queryForObject("SELECT count(*) FROM ledger_entries WHERE booking_id=?",Integer.class,result.bookingId())).isEqualTo(5);
  assertThat(db.queryForObject("SELECT amount FROM ledger_entries WHERE booking_id=? AND entry_type='PLATFORM_COMMISSION'",BigDecimal.class,result.bookingId())).isEqualByComparingTo(commission);assertThat(db.queryForObject("SELECT amount FROM ledger_entries WHERE booking_id=? AND entry_type='HELPER_EARNING'",BigDecimal.class,result.bookingId())).isEqualByComparingTo(BigDecimal.valueOf(captured.path("baseBreakdown").path("totalMinor").asLong()-captured.path("grossCommissionMinor").asLong(),2));assertThat(db.queryForObject("SELECT sum(amount) FROM ledger_entries WHERE booking_id=? AND entry_type<>'CUSTOMER_PAYMENT'",BigDecimal.class,result.bookingId())).isEqualByComparingTo(order.amount());
 }
}
