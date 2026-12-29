package com.dosth.backend.catalog;
import com.dosth.backend.dynamic.*;
import com.dosth.backend.admin.AdminTestSupport;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.http.MediaType;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
@TestPropertySource(properties={"dynamic.booking.quote-policy-approved=true","dynamic.booking.quote-ttl=PT5M","dynamic.booking.pricing-approved=true","dynamic.booking.scheduling-policy-approved=true","dynamic.booking.scheduling-horizon=P7D","dynamic.booking.non-hourly-financial-approved=true","dynamic.booking.non-hourly-fee-percent=2","dynamic.booking.non-hourly-gst-percent-on-fee=18"})
class BookingQuoteIntegrationTest extends CatalogApiTestSupport {
 @Autowired ServiceConfigurationManagement configs;@Autowired BookingQuoteService quotes;
 @MockitoBean DirectBookingEligibility directEligibility;
 private long[] service() throws Exception {long c=category(true),t=task(c,true);configs.draft(admin,c,t,new ServiceConfigurationManagement.Draft("FIXED",json.readTree("{\"currency\":\"INR\",\"priceMinor\":10000,\"fields\":[]}"),true,false,null,null,0));long rev=db.queryForObject("SELECT r.id FROM service_configuration_revisions r JOIN service_configurations s ON s.id=r.configuration_id WHERE s.task_id=?",Long.class,t);configs.publish(admin,c,t,rev,1);return new long[]{c,t};}
 private long[] hourlyService() throws Exception {long c=category(true),t=task(c,true);configs.draft(admin,c,t,new ServiceConfigurationManagement.Draft("HOURLY",json.readTree("{\"currency\":\"INR\",\"duration\":{\"minimum\":1,\"maximum\":4,\"step\":0.5,\"defaultValue\":1,\"unitLabel\":\"hours\"},\"fields\":[]}"),true,false,null,null,0));long rev=db.queryForObject("SELECT r.id FROM service_configuration_revisions r JOIN service_configurations s ON s.id=r.configuration_id WHERE s.task_id=?",Long.class,t);configs.publish(admin,c,t,rev,1);return new long[]{c,t};}
 private String request(long[] ids){return "{\"bookingDraft\":{\"categoryId\":"+ids[0]+",\"taskId\":"+ids[1]+",\"schemaVersion\":1,\"fieldValues\":{},\"priceMinor\":1},\"bookingMode\":\"INSTANT\",\"addressText\":\"Isolated test address\",\"latitude\":20,\"longitude\":85}";}
 @Test void persistsAuthoritativeQuoteWithoutCreatingBooking() throws Exception{
  var ids=service();long before=db.queryForObject("SELECT count(*) FROM bookings",Long.class);
  var response=api.perform(post("/api/v1/bookings/quote").header("Authorization","Bearer "+customerToken()).contentType(MediaType.APPLICATION_JSON).content(request(ids))).andExpect(status().isOk()).andExpect(jsonPath("$.breakdown.subtotalMinor").value(10000)).andExpect(jsonPath("$.breakdown.totalMinor").value(10236)).andExpect(jsonPath("$.schemaVersion").value(1)).andExpect(header().string("Cache-Control","no-store")).andReturn();
  var body=json.readTree(response.getResponse().getContentAsString());var id=java.util.UUID.fromString(body.path("quoteId").asText());assertThat(java.time.Instant.parse(body.path("expiresAt").asText())).isAfter(java.time.Instant.parse(body.path("createdAt").asText()));assertThat(db.queryForObject("SELECT count(*) FROM bookings",Long.class)).isEqualTo(before);assertThat(db.queryForObject("SELECT state FROM dynamic_booking_quotes WHERE id=?",String.class,id)).isEqualTo("OPEN");
  assertThatThrownBy(()->db.update("UPDATE dynamic_booking_quotes SET breakdown=jsonb_set(breakdown,'{totalMinor}','1') WHERE id=?",id)).isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
 }
 @Test void authenticationAndCustomerOwnershipAreEnforced() throws Exception {var body=request(service());api.perform(post("/api/v1/bookings/quote").contentType(MediaType.APPLICATION_JSON).content(body)).andExpect(status().isUnauthorized());api.perform(post("/api/v1/bookings/quote").header("Authorization","Bearer "+token).contentType(MediaType.APPLICATION_JSON).content(body)).andExpect(status().isForbidden());}
 @Test void invalidContextCannotPersistQuote() throws Exception {var ids=service();long before=db.queryForObject("SELECT count(*) FROM dynamic_booking_quotes",Long.class);String body=request(ids).replace("\"latitude\":20","\"latitude\":91");api.perform(post("/api/v1/bookings/quote").header("Authorization","Bearer "+customerToken()).contentType(MediaType.APPLICATION_JSON).content(body)).andExpect(status().isBadRequest());assertThat(db.queryForObject("SELECT count(*) FROM dynamic_booking_quotes",Long.class)).isEqualTo(before);}
 @Test void schemaVersionCannotWrapToAnApprovedVersion() throws Exception{var ids=service();api.perform(post("/api/v1/bookings/quote").header("Authorization","Bearer "+customerToken()).contentType(MediaType.APPLICATION_JSON).content(request(ids).replace("\"schemaVersion\":1","\"schemaVersion\":4294967297"))).andExpect(status().isBadRequest());}
 private long[] scheduledHourlyService() throws Exception {long c=category(true),t=task(c,true);configs.draft(admin,c,t,new ServiceConfigurationManagement.Draft("HOURLY",json.readTree("{\"currency\":\"INR\",\"duration\":{\"minimum\":1,\"maximum\":4,\"step\":0.5,\"defaultValue\":1,\"unitLabel\":\"hours\"},\"fields\":[]}"),true,true,null,null,0));long rev=db.queryForObject("SELECT r.id FROM service_configuration_revisions r JOIN service_configurations s ON s.id=r.configuration_id WHERE s.task_id=?",Long.class,t);configs.publish(admin,c,t,rev,1);return new long[]{c,t};}
 @Test void scheduledDirectQuoteValidatesScheduledEligibilityAndPersistsSelectedHelper() throws Exception {
  var ids=scheduledHourlyService();long customer=AdminTestSupport.createCustomerUser(db,"ACTIVE");long selected=98765L;
  String token=AdminTestSupport.generateToken(encoder,issuer,appAudience,customer,"CUSTOMER");
  Instant scheduledAt=Instant.now().plusSeconds(7200).truncatedTo(java.time.temporal.ChronoUnit.SECONDS);
  String body="{\"bookingDraft\":{\"categoryId\":"+ids[0]+",\"taskId\":"+ids[1]+",\"schemaVersion\":1,\"durationHours\":1.5,\"fieldValues\":{}},\"bookingMode\":\"SCHEDULED\",\"scheduledAt\":\""+scheduledAt+"\",\"addressText\":\"Isolated direct scheduled address\",\"latitude\":20,\"longitude\":85,\"assignmentMode\":\"DIRECT\",\"selectedHelperId\":"+selected+"}";
  var res=api.perform(post("/api/v1/bookings/quote").header("Authorization","Bearer "+token).contentType(MediaType.APPLICATION_JSON).content(body))
      .andExpect(status().isOk())
      .andExpect(jsonPath("$.bookingMode").value("SCHEDULED"))
      .andExpect(jsonPath("$.assignmentMode").value("DIRECT"))
      .andExpect(jsonPath("$.selectedHelperId").value(selected))
      .andReturn();
  UUID id=UUID.fromString(json.readTree(res.getResponse().getContentAsString()).path("quoteId").asText());
  quotes.read(customer,id);
  verify(directEligibility,times(2)).requireScheduledEligible(eq(selected),eq(ids[0]),eq(ids[1]),any(Long.class),any(BigDecimal.class),any(BigDecimal.class),any(BigDecimal.class),eq(scheduledAt),any(Instant.class));
 }
 @Test void directQuoteStoresAndRechecksTheSelectedHelperSnapshot() throws Exception {
  var ids=hourlyService();long customer=AdminTestSupport.createCustomerUser(db,"ACTIVE");long selected=98765L;
  var draft=json.readTree("{\"categoryId\":"+ids[0]+",\"taskId\":"+ids[1]+",\"schemaVersion\":1,\"durationHours\":1.5,\"fieldValues\":{}}");
  var quote=new BookingQuoteService.Request(draft,"INSTANT","Isolated direct address",new BigDecimal("20"),new BigDecimal("85"),null,null,"DIRECT",selected);
  var created=quotes.create(customer,quote);UUID id=UUID.fromString(created.quoteId());
  assertThat(created.assignmentMode()).isEqualTo("DIRECT");assertThat(created.selectedHelperId()).isEqualTo(selected);
  assertThat(db.queryForObject("SELECT context_snapshot->>'assignmentMode' FROM dynamic_booking_quotes WHERE id=?",String.class,id)).isEqualTo("DIRECT");
  assertThat(db.queryForObject("SELECT context_snapshot->>'selectedHelperId' FROM dynamic_booking_quotes WHERE id=?",String.class,id)).isEqualTo(Long.toString(selected));
  var read=quotes.read(customer,id);assertThat(read.assignmentMode()).isEqualTo("DIRECT");assertThat(read.selectedHelperId()).isEqualTo(selected);
  verify(directEligibility,times(2)).requireEligible(eq(selected),eq(ids[0]),eq(ids[1]),any(Long.class),any(BigDecimal.class),any(BigDecimal.class),any(BigDecimal.class),any(Instant.class));
 }
 @Test void scheduledHourlyFallbackQuotePersistsWithoutConfigurationAndRevalidatesRate() throws Exception {
  long c=category(true),t=task(c,true);db.update("INSERT INTO category_rates(category_id,hourly_rate,minimum_hours,commission_percent,effective_from) VALUES (?,350,1.5,12,now()-interval '1 minute')",c);
  long customer=AdminTestSupport.createCustomerUser(db,"ACTIVE");var draft=json.readTree("{\"categoryId\":"+c+",\"taskId\":"+t+",\"schemaVersion\":1,\"durationHours\":2,\"fieldValues\":{}}");
  var created=quotes.create(customer,new BookingQuoteService.Request(draft,"SCHEDULED","Scheduled fallback address",new BigDecimal("20"),new BigDecimal("85"),Instant.now().plusSeconds(7200),null));
  UUID id=UUID.fromString(created.quoteId());assertThat(created.pricingModel()).isEqualTo("HOURLY");assertThat(created.bookingMode()).isEqualTo("SCHEDULED");
  assertThat(db.queryForObject("SELECT pricing_source FROM dynamic_booking_quotes WHERE id=?",String.class,id)).isEqualTo("CATEGORY_RATE_FALLBACK");
  assertThat(db.queryForObject("SELECT configuration_id FROM dynamic_booking_quotes WHERE id=?",Long.class,id)).isNull();
  assertThat(quotes.read(customer,id).bookingMode()).isEqualTo("SCHEDULED");
 }
}
