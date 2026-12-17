package com.dosth.backend.catalog;
import com.dosth.backend.promotions.*;
import com.dosth.backend.dynamic.*;
import com.dosth.backend.admin.AdminTestSupport;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.TestPropertySource;
import java.math.BigDecimal;
import java.util.UUID;
import static org.assertj.core.api.Assertions.*;

/** Explicit synthetic quote policies. Confirmation remains disabled until redemption is implemented. */
@TestPropertySource(properties={"dynamic.booking.quote-policy-approved=true","dynamic.booking.quote-ttl=PT5M","dynamic.booking.pricing-approved=true","dynamic.booking.confirmation-policy-approved=true","dynamic.promotions.quote-discounts-approved=true","dynamic.promotions.discount-basis=SERVICE_SUBTOTAL","dynamic.promotions.tax-policy=UNCHANGED_PRE_DISCOUNT","dynamic.promotions.funding-policy=PLATFORM_COMMISSION_ONLY","dynamic.promotions.rounding=HALF_UP"})
class PromotionalQuoteIntegrationTest extends CatalogApiTestSupport {
 @Autowired OfferManagement offers;@Autowired BookingQuoteService quotes;@Autowired BookingConfirmationService confirmations;@Autowired ServiceConfigurationManagement configs;
 record Fixture(long customer,BookingQuoteService.Request request){}
 private Fixture fixture(String offer) throws Exception {
  long c=category(true),t=task(c,true);configs.draft(admin,c,t,new ServiceConfigurationManagement.Draft("HOURLY",json.readTree("{\"currency\":\"INR\",\"fields\":[],\"duration\":{\"minimum\":1,\"maximum\":4,\"step\":0.5,\"defaultValue\":1,\"unitLabel\":\"hours\"}}"),true,false,null,null,0));long rev=db.queryForObject("SELECT r.id FROM service_configuration_revisions r JOIN service_configurations s ON s.id=r.configuration_id WHERE s.task_id=?",Long.class,t);configs.publish(admin,c,t,rev,1);long customer=AdminTestSupport.createCustomerUser(db,"ACTIVE");var draft=json.createObjectNode().put("categoryId",c).put("taskId",t).put("schemaVersion",1).put("durationHours",1);draft.putObject("fieldValues");return new Fixture(customer,new BookingQuoteService.Request(draft,"INSTANT","Synthetic discount address",new BigDecimal("20"),new BigDecimal("85"),null,offer));
 }
 private UUID offer(String discount) throws Exception{return UUID.fromString(offers.save(admin,null,json.readTree("{\"title\":\"Quote synthetic offer\",\"active\":true,\"currency\":\"INR\",\"discount\":"+discount+"}")).path("id").asText());}
 @Test void percentageAndFixedDiscountQuotesUseServerAmountsAndPreserveTax() throws Exception {
  for(String discount:new String[]{"{\"type\":\"FIXED_AMOUNT\",\"amountMinor\":100,\"currency\":\"INR\"}","{\"type\":\"PERCENTAGE\",\"percentage\":10,\"maximumDiscountMinor\":100}"}){
   UUID id=offer(discount);var f=fixture(id.toString());var quote=quotes.create(f.customer(),f.request());assertThat(quote.breakdown().discountMinor()).isEqualTo(100);assertThat(quote.breakdown().totalMinor()).isEqualTo(quote.breakdown().subtotalMinor()+quote.breakdown().feeMinor()+quote.breakdown().taxMinor()-100);assertThat(quotes.read(f.customer(),UUID.fromString(quote.quoteId()))).isEqualTo(quote);
   var clean=f.request();var without=quotes.create(f.customer(),new BookingQuoteService.Request(clean.bookingDraft(),clean.bookingMode(),clean.addressText(),clean.latitude(),clean.longitude(),null,null));assertThat(without.breakdown().discountMinor()).isZero();assertThat(without.breakdown().taxMinor()).isEqualTo(quote.breakdown().taxMinor());
   assertThatThrownBy(()->confirmations.confirm(f.customer(),new BookingConfirmationService.Request(UUID.fromString(quote.quoteId()),"not-enabled"))).isInstanceOf(com.dosth.backend.common.exception.ApiException.class).hasMessageContaining("not enabled");
  }
 }
 @Test void revisedOfferInvalidatesQuoteInsteadOfIncreasingPayable() throws Exception {
  UUID id=offer("{\"type\":\"FIXED_AMOUNT\",\"amountMinor\":100,\"currency\":\"INR\"}");var f=fixture(id.toString());var quote=quotes.create(f.customer(),f.request());offers.save(admin,id,json.readTree("{\"expectedVersion\":1,\"title\":\"Changed\"}"));assertThatThrownBy(()->quotes.read(f.customer(),UUID.fromString(quote.quoteId()))).isInstanceOf(com.dosth.backend.common.exception.ApiException.class).hasMessageContaining("changed");
 }
 @Test void unsupportedFundingCannotReduceHelperEarnings() throws Exception {
  UUID id=offer("{\"type\":\"PERCENTAGE\",\"percentage\":90}");var f=fixture(id.toString());long before=db.queryForObject("SELECT count(*) FROM dynamic_booking_quotes",Long.class);assertThatThrownBy(()->quotes.create(f.customer(),f.request())).isInstanceOf(com.dosth.backend.common.exception.ApiException.class).hasMessageContaining("funding");assertThat(db.queryForObject("SELECT count(*) FROM dynamic_booking_quotes",Long.class)).isEqualTo(before);
 }
}
