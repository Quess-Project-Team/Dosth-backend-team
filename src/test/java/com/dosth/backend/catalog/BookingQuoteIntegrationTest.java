package com.dosth.backend.catalog;
import com.dosth.backend.dynamic.*;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.TestPropertySource;
import org.springframework.http.MediaType;
import static org.assertj.core.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
@TestPropertySource(properties={"dynamic.booking.quote-policy-approved=true","dynamic.booking.quote-ttl=PT5M","dynamic.booking.pricing-approved=true","dynamic.booking.non-hourly-financial-approved=true","dynamic.booking.non-hourly-fee-percent=2","dynamic.booking.non-hourly-gst-percent-on-fee=18"})
class BookingQuoteIntegrationTest extends CatalogApiTestSupport {
 @Autowired ServiceConfigurationManagement configs;
 private long[] service() throws Exception {long c=category(true),t=task(c,true);configs.draft(admin,c,t,new ServiceConfigurationManagement.Draft("FIXED",json.readTree("{\"currency\":\"INR\",\"priceMinor\":10000,\"fields\":[]}"),true,false,null,null,0));long rev=db.queryForObject("SELECT r.id FROM service_configuration_revisions r JOIN service_configurations s ON s.id=r.configuration_id WHERE s.task_id=?",Long.class,t);configs.publish(admin,c,t,rev,1);return new long[]{c,t};}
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
}
