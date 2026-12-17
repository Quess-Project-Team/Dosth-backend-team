package com.dosth.backend.catalog;
import com.dosth.backend.dynamic.*;
import com.dosth.backend.admin.AdminTestSupport;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import java.time.*;
import java.math.BigDecimal;
import static org.mockito.Mockito.*;
import static org.assertj.core.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
@TestPropertySource(properties={"dynamic.booking.quote-policy-approved=true","dynamic.booking.quote-ttl=PT5M","dynamic.booking.pricing-approved=true","dynamic.booking.non-hourly-financial-approved=true","dynamic.booking.non-hourly-fee-percent=2","dynamic.booking.non-hourly-gst-percent-on-fee=18"})
class BookingQuoteLifecycleIntegrationTest extends CatalogApiTestSupport {
 @Autowired BookingQuoteService quotes;@Autowired ServiceConfigurationManagement configs;@MockitoSpyBean DynamicBookingClock time;
 private final Instant base=Instant.parse("2030-01-01T00:00:00Z");
 @BeforeEach void deterministicTime(){doReturn(base).when(time).now();}
 record Fixture(BookingQuoteService.Quote quote,long customer,long category,long task,String token){}
 private Fixture fixture() throws Exception{
  long c=category(true),t=task(c,true);configs.draft(admin,c,t,new ServiceConfigurationManagement.Draft("FIXED",json.readTree("{\"currency\":\"INR\",\"priceMinor\":10000,\"fields\":[]}"),true,false,null,null,0));long rev=db.queryForObject("SELECT r.id FROM service_configuration_revisions r JOIN service_configurations s ON s.id=r.configuration_id WHERE s.task_id=?",Long.class,t);configs.publish(admin,c,t,rev,1);
  long customer=AdminTestSupport.createCustomerUser(db,"ACTIVE");String bearer=AdminTestSupport.generateToken(encoder,issuer,appAudience,customer,"CUSTOMER");
  var draft=json.readTree("{\"categoryId\":"+c+",\"taskId\":"+t+",\"schemaVersion\":1,\"fieldValues\":{},\"priceMinor\":1}");
  var q=quotes.create(customer,new BookingQuoteService.Request(draft,"INSTANT","Isolated fixture",new BigDecimal("20"),new BigDecimal("85"),null,null));return new Fixture(q,customer,c,t,bearer);
 }
 @Test void ownershipExpiryBoundaryAndSnapshotNormalization() throws Exception{
  var f=fixture();String path="/api/v1/bookings/quotes/"+f.quote().quoteId();
  api.perform(get(path).header("Authorization","Bearer "+f.token())).andExpect(status().isOk()).andExpect(jsonPath("$.quoteId").value(f.quote().quoteId())).andExpect(jsonPath("$.breakdown.totalMinor").value(10236));
  api.perform(get(path).header("Authorization","Bearer "+customerToken())).andExpect(status().isNotFound());
  assertThat(db.queryForObject("SELECT jsonb_exists(context_snapshot->'bookingDraft','priceMinor') FROM dynamic_booking_quotes WHERE id=?",Boolean.class,java.util.UUID.fromString(f.quote().quoteId()))).isFalse();
  doReturn(base.plusSeconds(300)).when(time).now();api.perform(get(path).header("Authorization","Bearer "+f.token())).andExpect(status().isGone()).andExpect(jsonPath("$.code").value("QUOTE_EXPIRED"));
 }
 @Test void deactivationInvalidatesWithoutChangingOriginalPrice() throws Exception{
  var f=fixture();configs.deactivate(admin,f.category(),f.task(),2);api.perform(get("/api/v1/bookings/quotes/"+f.quote().quoteId()).header("Authorization","Bearer "+f.token())).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("QUOTE_STALE"));
  assertThat(db.queryForObject("SELECT (breakdown->>'totalMinor')::bigint FROM dynamic_booking_quotes WHERE id=?",Long.class,java.util.UUID.fromString(f.quote().quoteId()))).isEqualTo(10236L);
 }
 @Test void newRateVersionRequiresFreshQuoteEvenWithSameValues() throws Exception{
  var f=fixture();db.update("INSERT INTO category_rates(category_id,hourly_rate,minimum_hours,commission_percent,effective_from) VALUES (?,299,1,10,now()-interval '1 minute')",f.category());
  api.perform(get("/api/v1/bookings/quotes/"+f.quote().quoteId()).header("Authorization","Bearer "+f.token())).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("QUOTE_STALE"));
 }
 @Test void extremeCoordinatePrecisionFailsBeforePersistence() throws Exception{
  var f=fixture();long count=db.queryForObject("SELECT count(*) FROM dynamic_booking_quotes",Long.class);
  var draft=json.readTree("{\"categoryId\":"+f.category()+",\"taskId\":"+f.task()+",\"schemaVersion\":1,\"fieldValues\":{}}");
  var request=new BookingQuoteService.Request(draft,"INSTANT","Fixture",new BigDecimal("1E-1000000000"),new BigDecimal("85"),null,null);
  assertThatThrownBy(()->quotes.create(f.customer(),request)).isInstanceOf(com.dosth.backend.common.exception.ApiException.class);
  assertThat(db.queryForObject("SELECT count(*) FROM dynamic_booking_quotes",Long.class)).isEqualTo(count);
 }
}
