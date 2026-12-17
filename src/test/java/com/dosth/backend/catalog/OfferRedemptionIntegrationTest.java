package com.dosth.backend.catalog;
import com.dosth.backend.promotions.*;
import com.dosth.backend.dynamic.*;
import com.dosth.backend.admin.AdminTestSupport;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import java.math.BigDecimal;
import java.util.*;
import java.util.concurrent.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

/** Synthetic isolated approvals exercise atomicity; production flags remain false. */
@TestPropertySource(properties={"dynamic.booking.quote-policy-approved=true","dynamic.booking.quote-ttl=PT5M","dynamic.booking.pricing-approved=true","dynamic.booking.confirmation-policy-approved=true","dynamic.promotions.quote-discounts-approved=true","dynamic.promotions.discount-basis=SERVICE_SUBTOTAL","dynamic.promotions.tax-policy=UNCHANGED_PRE_DISCOUNT","dynamic.promotions.funding-policy=PLATFORM_COMMISSION_ONLY","dynamic.promotions.rounding=HALF_UP","dynamic.promotions.redemption-approved=true","dynamic.promotions.financial-integration-approved=true","dynamic.promotions.refund-policy=MANUAL_REVIEW","dynamic.promotions.redemption-restoration-policy=NONE","dynamic.promotions.overtime-policy=DISABLED","dynamic.promotions.hourly-billing-policy=QUOTED_DURATION"})
class OfferRedemptionIntegrationTest extends CatalogApiTestSupport {
 @Autowired OfferManagement offers;@Autowired BookingQuoteService quotes;@Autowired BookingConfirmationService confirmations;@Autowired ServiceConfigurationManagement configs;@MockitoSpyBean OfferRedemption redemption;@Autowired com.dosth.backend.dynamic.DynamicFinancialSnapshot financial;@Autowired com.dosth.backend.service.BillService bills;
 record Fixture(long customer,UUID quote){}
 private UUID offer(int limit,int customerLimit) throws Exception{return UUID.fromString(offers.save(admin,null,json.readTree("{\"title\":\"Redemption synthetic\",\"active\":true,\"globalLimit\":"+limit+",\"perCustomerLimit\":"+customerLimit+",\"discount\":{\"type\":\"FIXED_AMOUNT\",\"amountMinor\":100,\"currency\":\"INR\"}}")).path("id").asText());}
 private Fixture fixture(UUID offer,Long owner) throws Exception {
  long c=category(true),t=task(c,true);configs.draft(admin,c,t,new ServiceConfigurationManagement.Draft("HOURLY",json.readTree("{\"currency\":\"INR\",\"fields\":[],\"duration\":{\"minimum\":1,\"maximum\":4,\"step\":0.5,\"defaultValue\":1,\"unitLabel\":\"hours\"}}"),true,false,null,null,0));long rev=db.queryForObject("SELECT r.id FROM service_configuration_revisions r JOIN service_configurations s ON s.id=r.configuration_id WHERE s.task_id=?",Long.class,t);configs.publish(admin,c,t,rev,1);long customer=owner==null?AdminTestSupport.createCustomerUser(db,"ACTIVE"):owner;var draft=json.createObjectNode().put("categoryId",c).put("taskId",t).put("schemaVersion",1).put("durationHours",1);draft.putObject("fieldValues");return new Fixture(customer,UUID.fromString(quotes.create(customer,new BookingQuoteService.Request(draft,"INSTANT","Synthetic redemption address",new BigDecimal("20"),new BigDecimal("85"),null,offer.toString())).quoteId()));
 }
 private BookingConfirmationService.Result confirm(Fixture f,String key){return confirmations.confirm(f.customer(),new BookingConfirmationService.Request(f.quote(),key));}
 @Test void concurrentCustomersCannotExceedLastRedemption() throws Exception {
  UUID offer=offer(1,1);var first=fixture(offer,null);var second=fixture(offer,null);var ready=new CountDownLatch(2);var start=new CountDownLatch(1);var pool=Executors.newFixedThreadPool(2);var futures=new ArrayList<Future<Integer>>();
  try{for(var f:List.of(first,second))futures.add(pool.submit(()->{ready.countDown();if(!start.await(10,TimeUnit.SECONDS))throw new IllegalStateException("Barrier timeout");try{confirm(f,"last-unit");return 200;}catch(com.dosth.backend.common.exception.ApiException e){return e.getStatus().value();}}));assertThat(ready.await(10,TimeUnit.SECONDS)).isTrue();start.countDown();var statuses=new ArrayList<Integer>();for(var future:futures)statuses.add(future.get(30,TimeUnit.SECONDS));assertThat(statuses).containsExactlyInAnyOrder(200,409);}finally{start.countDown();pool.shutdownNow();pool.awaitTermination(10,TimeUnit.SECONDS);}
  assertThat(db.queryForObject("SELECT count(*) FROM booking_offer_redemptions WHERE offer_id=?",Integer.class,offer)).isEqualTo(1);assertThat(db.queryForObject("SELECT count(*) FROM dynamic_booking_quotes WHERE id IN (?,?) AND state='CONSUMED'",Integer.class,first.quote(),second.quote())).isEqualTo(1);
 }
 @Test void perCustomerLimitAndDurableRetryDoNotDoubleRedeem() throws Exception {
  UUID offer=offer(10,1);var first=fixture(offer,null);var second=fixture(offer,first.customer());var result=confirm(first,"stable");assertThat(confirm(first,"stable")).isEqualTo(result);assertThatThrownBy(()->confirm(second,"another")).isInstanceOf(com.dosth.backend.common.exception.ApiException.class);assertThat(db.queryForObject("SELECT count(*) FROM booking_offer_redemptions WHERE offer_id=?",Integer.class,offer)).isEqualTo(1);
 }
 @Test void failureAfterRedemptionRollsBackBookingReceiptAndQuoteThenRetries() throws Exception {
  UUID offer=offer(2,2);var f=fixture(offer,null);long before=db.queryForObject("SELECT count(*) FROM bookings",Long.class);OfferRedemption target=org.springframework.test.util.AopTestUtils.getUltimateTargetObject(redemption);doAnswer(call->{call.callRealMethod();throw new IllegalStateException("Synthetic failure after redemption");}).when(target).consume(eq(f.customer()),eq(f.quote()),anyLong(),any(),anyLong());
  assertThatThrownBy(()->confirm(f,"rollback")).isInstanceOf(IllegalStateException.class);assertThat(db.queryForObject("SELECT count(*) FROM bookings",Long.class)).isEqualTo(before);assertThat(db.queryForObject("SELECT count(*) FROM booking_offer_redemptions WHERE quote_id=?",Integer.class,f.quote())).isZero();assertThat(db.queryForObject("SELECT count(*) FROM dynamic_booking_confirmations WHERE quote_id=?",Integer.class,f.quote())).isZero();assertThat(db.queryForObject("SELECT state FROM dynamic_booking_quotes WHERE id=?",String.class,f.quote())).isEqualTo("OPEN");reset(target);assertThat(confirm(f,"rollback").bookingId()).isPositive();
 }
 @Test void capturedFundingPreservesHelperEarningsAndDoesNotRepriceBill() throws Exception {
  UUID offer=offer(2,2);var f=fixture(offer,null);var result=confirm(f,"financial-snapshot");db.update("UPDATE bookings SET status='COMPLETED' WHERE id=?",result.bookingId());var bill=bills.getOrCreateBill(result.bookingId());
  var snapshot=json.readTree(db.queryForObject("SELECT financial_snapshot::text FROM dynamic_booking_confirmations WHERE booking_id=?",String.class,result.bookingId()));var promo=snapshot.path("context_snapshot").path("offerSnapshot");BigDecimal expectedCommission=BigDecimal.valueOf(promo.path("netCommissionMinor").asLong(),2);
  assertThat(bill.commissionAmount()).isEqualByComparingTo(expectedCommission);assertThat(bill.totalAmount()).isEqualByComparingTo(BigDecimal.valueOf(snapshot.path("breakdown").path("totalMinor").asLong(),2));
  var legacy=com.dosth.backend.service.PaymentSplitCalculator.calculate(bill.totalAmount(),bill.commissionPercentSnapshot(),BigDecimal.ZERO,BigDecimal.ZERO,BigDecimal.ZERO,BigDecimal.ZERO);var corrected=financial.adjustSplit(result.bookingId(),legacy);
  assertThat(corrected.commission()).isEqualByComparingTo(expectedCommission).isNotEqualByComparingTo(legacy.commission());assertThat(corrected.helperEarning()).isEqualByComparingTo(BigDecimal.valueOf(promo.path("baseBreakdown").path("totalMinor").asLong()-promo.path("grossCommissionMinor").asLong(),2));assertThat(corrected.commission().add(corrected.helperEarning()).add(corrected.gatewayFee()).add(corrected.gatewayTax())).isEqualByComparingTo(corrected.total());
  assertThatThrownBy(()->financial.requireHourlyOvertime(result.bookingId())).isInstanceOf(com.dosth.backend.common.exception.ApiException.class);assertThat(bills.getOrCreateBill(result.bookingId())).isEqualTo(bill);
 }
}
