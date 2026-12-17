package com.dosth.backend.catalog;
import com.dosth.backend.promotions.*;
import com.dosth.backend.dynamic.*;
import com.dosth.backend.admin.AdminTestSupport;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.TestPropertySource;
import org.springframework.http.MediaType;
import java.math.BigDecimal;
import java.util.UUID;
import static org.assertj.core.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@TestPropertySource(properties={"dynamic.booking.quote-policy-approved=true","dynamic.booking.quote-ttl=PT5M","dynamic.booking.pricing-approved=true"})
class OfferEligibilityIntegrationTest extends CatalogApiTestSupport {
 @Autowired OfferEligibility eligibility;@Autowired OfferManagement offers;@Autowired BookingQuoteService quotes;@Autowired ServiceConfigurationManagement configs;
 record Fixture(long customer,long category,long task,BookingQuoteService.Quote quote){}
 private Fixture fixture() throws Exception {
  long c=category(true),t=task(c,true);configs.draft(admin,c,t,new ServiceConfigurationManagement.Draft("HOURLY",json.readTree("{\"currency\":\"INR\",\"fields\":[],\"duration\":{\"minimum\":1,\"maximum\":4,\"step\":0.5,\"defaultValue\":1,\"unitLabel\":\"hours\"}}"),true,false,null,null,0));long revision=db.queryForObject("SELECT r.id FROM service_configuration_revisions r JOIN service_configurations s ON s.id=r.configuration_id WHERE s.task_id=?",Long.class,t);configs.publish(admin,c,t,revision,1);long customer=AdminTestSupport.createCustomerUser(db,"ACTIVE");var draft=json.createObjectNode().put("categoryId",c).put("taskId",t).put("schemaVersion",1).put("durationHours",1);draft.putObject("fieldValues");return new Fixture(customer,c,t,quotes.create(customer,new BookingQuoteService.Request(draft,"INSTANT","Synthetic eligibility address",new BigDecimal("20"),new BigDecimal("85"),null,null)));
 }
 private UUID offer(String extra) throws Exception{return UUID.fromString(offers.save(admin,null,json.readTree("{\"title\":\"Eligibility synthetic\",\"active\":true,\"discount\":{\"type\":\"FIXED_AMOUNT\",\"amountMinor\":100,\"currency\":\"INR\"}"+extra+"}")).path("id").asText());}
 private JsonNode find(long customer,OfferEligibility.Context context,UUID id){return eligibility.evaluate(customer,context).stream().filter(n->n.path("offer").path("id").asText().equals(id.toString())).findFirst().orElseThrow();}
 @Test void contextOnlyIsUnknownButAuthoritativeQuoteCanEstablishEligibility() throws Exception {
  var f=fixture();UUID id=offer("");long bookings=db.queryForObject("SELECT count(*) FROM bookings",Long.class),redemptions=db.queryForObject("SELECT count(*) FROM booking_offer_redemptions",Long.class),quoteCount=db.queryForObject("SELECT count(*) FROM dynamic_booking_quotes",Long.class);
  assertThat(find(f.customer(),new OfferEligibility.Context(f.category(),f.task(),"INSTANT",null,null),id).path("status").asText()).isEqualTo("UNKNOWN");var result=find(f.customer(),new OfferEligibility.Context(f.category(),f.task(),"INSTANT",null,UUID.fromString(f.quote().quoteId())),id);assertThat(result.path("status").asText()).isEqualTo("ELIGIBLE");System.out.println("R23_MOBILE_ELIGIBILITY="+result);
  assertThat(db.queryForObject("SELECT count(*) FROM bookings",Long.class)).isEqualTo(bookings);assertThat(db.queryForObject("SELECT count(*) FROM booking_offer_redemptions",Long.class)).isEqualTo(redemptions);assertThat(db.queryForObject("SELECT count(*) FROM dynamic_booking_quotes",Long.class)).isEqualTo(quoteCount);
 }
 @Test void rulesWindowsMinimumAndQuoteOwnershipAreAuthoritative() throws Exception {
  var f=fixture();var context=new OfferEligibility.Context(f.category(),f.task(),"INSTANT",null,UUID.fromString(f.quote().quoteId()));UUID wrong=offer(",\"eligibilityRules\":{\"categoryIds\":["+category(true)+"]}"),minimum=offer(",\"minimumSubtotalMinor\":999999999"),future=offer(",\"startsAt\":\"2099-01-01T00:00:00Z\"");
  for(UUID id:java.util.List.of(wrong,minimum,future))assertThat(find(f.customer(),context,id).path("status").asText()).isEqualTo("INELIGIBLE");long other=AdminTestSupport.createCustomerUser(db,"ACTIVE");assertThatThrownBy(()->eligibility.evaluate(other,context)).isInstanceOf(com.dosth.backend.common.exception.ApiException.class).hasMessageContaining("not found");
 }
 @Test void endpointRequiresCustomerRoleAndValidContext() throws Exception {
  api.perform(post("/api/v1/promotions/offers/eligibility").contentType(MediaType.APPLICATION_JSON).content("{}")).andExpect(status().isUnauthorized());api.perform(post("/api/v1/promotions/offers/eligibility").header("Authorization","Bearer "+token).contentType(MediaType.APPLICATION_JSON).content("{}")).andExpect(status().isForbidden());api.perform(post("/api/v1/promotions/offers/eligibility").header("Authorization","Bearer "+customerToken()).contentType(MediaType.APPLICATION_JSON).content("{}")).andExpect(status().isBadRequest());
 }
}
