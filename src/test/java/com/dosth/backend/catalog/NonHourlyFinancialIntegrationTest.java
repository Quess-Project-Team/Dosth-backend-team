package com.dosth.backend.catalog;

import com.dosth.backend.dynamic.*;
import com.dosth.backend.admin.AdminTestSupport;
import com.dosth.backend.service.*;
import com.dosth.backend.dto.CustomerMobileDtos.BookingCancellationRequest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.TestPropertySource;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;
import static org.assertj.core.api.Assertions.*;

/** All policy values below are synthetic isolated-test approvals, not production defaults. */
@TestPropertySource(properties={"dynamic.booking.quote-policy-approved=true","dynamic.booking.quote-ttl=PT5M","dynamic.booking.pricing-approved=true","dynamic.booking.confirmation-policy-approved=true","dynamic.booking.non-hourly-financial-approved=true","dynamic.booking.non-hourly-fee-percent=2","dynamic.booking.non-hourly-gst-percent-on-fee=18","dynamic.booking.non-hourly-lifecycle-approved=true","dynamic.booking.non-hourly-commission-basis=QUOTED_TOTAL","dynamic.booking.non-hourly-overtime-policy=DISABLED","dynamic.booking.non-hourly-cancellation-policy=PRE_SERVICE_NO_CHARGE","dynamic.booking.non-hourly-refund-policy=MANUAL_REVIEW","dynamic.booking.scheduling-policy-approved=true","dynamic.booking.scheduling-horizon=P7D"})
class NonHourlyFinancialIntegrationTest extends CatalogApiTestSupport {
 @Autowired ServiceConfigurationManagement configs;@Autowired BookingQuoteService quotes;@Autowired BookingConfirmationService confirmations;@Autowired BillService bills;@Autowired CustomerBookingService bookings;@Autowired DynamicFinancialSnapshot financial;@Autowired PaymentService payments;@Autowired com.dosth.backend.config.PaymentProperties paymentPolicy;
 record Fixture(long customer,BookingQuoteService.Quote quote){}
 private Fixture fixture(String model,boolean scheduled,boolean duration) throws Exception {
  long category=category(true),task=task(category,true);
  String pricing=switch(model){case "FIXED"->"\"priceMinor\":10001";case "QUANTITY"->"\"unitPriceMinor\":4000,\"quantity\":{\"minimum\":0.5,\"maximum\":10,\"step\":0.5,\"defaultValue\":1,\"unitLabel\":\"items\"}";default->"\"packages\":[{\"id\":\"deep\",\"name\":\"Deep clean\",\"active\":true,\"priceMinor\":99999}]";};
  var definition=json.readTree("{\"currency\":\"INR\",\"fields\":[],"+pricing+(duration?",\"executionDurationHours\":2":"")+"}");
  configs.draft(admin,category,task,new ServiceConfigurationManagement.Draft(model,definition,true,true,null,null,0));long revision=db.queryForObject("SELECT r.id FROM service_configuration_revisions r JOIN service_configurations s ON s.id=r.configuration_id WHERE s.task_id=?",Long.class,task);configs.publish(admin,category,task,revision,1);
  long customer=AdminTestSupport.createCustomerUser(db,"ACTIVE");
  var draft=json.createObjectNode().put("categoryId",category).put("taskId",task).put("schemaVersion",1);draft.putObject("fieldValues");if(model.equals("QUANTITY"))draft.put("quantity",1.5);if(model.equals("PACKAGE"))draft.put("packageId","deep");
  return new Fixture(customer,quotes.create(customer,new BookingQuoteService.Request(draft,scheduled?"SCHEDULED":"INSTANT","Isolated test address",new BigDecimal("20"),new BigDecimal("85"),scheduled?Instant.now().plusSeconds(30*60):null,null)));
 }
 private BookingConfirmationService.Result confirm(Fixture f){return confirmations.confirm(f.customer(),new BookingConfirmationService.Request(UUID.fromString(f.quote().quoteId()),UUID.randomUUID().toString()));}
 @ParameterizedTest @ValueSource(strings={"FIXED","QUANTITY","PACKAGE"})
 void authoritativePriceSurvivesDurationAndCatalogChanges(String model) throws Exception {
  var f=fixture(model,false,true);var result=confirm(f);var details=bookings.getBookingDetails(f.customer(),result.bookingId());
  assertThat(details.estimateAmount()).isEqualByComparingTo(BigDecimal.valueOf(f.quote().breakdown().totalMinor(),2));assertThat(details.estimatedHours()).isEqualByComparingTo("2");
  assertThat(bills.getBillForRead(result.bookingId()).totalAmount()).isEqualByComparingTo(details.estimateAmount());
  financial.requireHourlyOvertime(-1L);assertThatThrownBy(()->financial.requireHourlyOvertime(result.bookingId())).isInstanceOf(com.dosth.backend.common.exception.ApiException.class).hasMessageContaining("separately approved quote");
  db.update("UPDATE bookings SET status='COMPLETED',estimated_hours=4 WHERE id=?",result.bookingId());
  var bill=bills.getOrCreateBill(result.bookingId());assertThat(bill.totalAmount()).isEqualByComparingTo(details.estimateAmount());assertThat(bill.actualMinutes()).isEqualTo(240);assertThat(bill.billableMinutes()).isZero();assertThat(bill.subtotalAmount()).isEqualByComparingTo(BigDecimal.valueOf(f.quote().breakdown().subtotalMinor(),2));assertThat(bills.getOrCreateBill(result.bookingId())).isEqualTo(bill);
  long helper=AdminTestSupport.createHelperUser(db,"APPROVED");db.update("UPDATE bookings SET helper_id=? WHERE id=?",helper,result.bookingId());var order=payments.createOrder(f.customer(),result.bookingId());assertThat(order.amountPaise()).isEqualTo(f.quote().breakdown().totalMinor());
  var entity=json.createObjectNode().put("id","pay_synthetic_"+UUID.randomUUID()).put("order_id",order.orderId()).put("amount",order.amountPaise()).put("currency","INR").put("status","captured").put("method","upi").put("fee",0).put("tax",0);
  var body=json.createObjectNode().put("event","payment.captured");body.putObject("payload").putObject("payment").set("entity",entity);byte[] raw=json.writeValueAsBytes(body);var mac=javax.crypto.Mac.getInstance("HmacSHA256");mac.init(new javax.crypto.spec.SecretKeySpec(paymentPolicy.getMock().getWebhookSecret().getBytes(java.nio.charset.StandardCharsets.UTF_8),"HmacSHA256"));String signature=java.util.HexFormat.of().formatHex(mac.doFinal(raw));
  api.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/api/v1/payments/webhook").contentType(org.springframework.http.MediaType.APPLICATION_JSON).header("X-Razorpay-Signature",signature).header("X-Razorpay-Event-Id","evt_synthetic_"+UUID.randomUUID()).content(raw)).andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk());
  assertThat(db.queryForObject("SELECT status::text FROM payments WHERE id=?",String.class,order.paymentId())).isEqualTo("SUCCESS");assertThat(db.queryForObject("SELECT count(*) FROM ledger_entries WHERE booking_id=?",Integer.class,result.bookingId())).isEqualTo(5);
  BigDecimal customerPaid=db.queryForObject("SELECT amount FROM ledger_entries WHERE booking_id=? AND entry_type='CUSTOMER_PAYMENT'",BigDecimal.class,result.bookingId());BigDecimal distributed=db.queryForObject("SELECT sum(amount) FROM ledger_entries WHERE booking_id=? AND entry_type<>'CUSTOMER_PAYMENT'",BigDecimal.class,result.bookingId());assertThat(customerPaid).isEqualByComparingTo(bill.totalAmount());assertThat(distributed).isEqualByComparingTo(customerPaid);
  assertThat(bookings.listBookings(f.customer(),"HISTORY",0,10).content()).extracting("id").contains(result.bookingId());
  assertThatThrownBy(()->db.update("UPDATE dynamic_booking_confirmations SET financial_snapshot='{}' WHERE booking_id=?",result.bookingId())).isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
 }
 @Test void scheduledPlacementAndPreServiceCancellationPreserveSnapshots() throws Exception {
  var f=fixture("FIXED",true,true);var result=confirm(f);var before=bookings.getBookingDetails(f.customer(),result.bookingId());assertThat(before.bookingType()).isEqualTo("SCHEDULED");assertThat(before.scheduledAt()).isNotNull();
  var cancelled=bookings.cancelBooking(f.customer(),result.bookingId(),new BookingCancellationRequest("Synthetic cancellation"));assertThat(cancelled.status()).isEqualTo("CANCELLED");assertThat(cancelled.estimateAmount()).isEqualByComparingTo(before.estimateAmount());assertThat(db.queryForObject("SELECT count(*) FROM payments WHERE booking_id=?",Integer.class,result.bookingId())).isZero();
 }
 @Test void missingExecutionPolicyRollsBackConfirmation() throws Exception {
  var f=fixture("FIXED",false,false);assertThatThrownBy(()->confirm(f)).isInstanceOf(com.dosth.backend.common.exception.ApiException.class);assertThat(db.queryForObject("SELECT state FROM dynamic_booking_quotes WHERE id=?",String.class,UUID.fromString(f.quote().quoteId()))).isEqualTo("OPEN");
 }
}
