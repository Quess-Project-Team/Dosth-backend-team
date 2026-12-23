package com.dosth.backend.catalog;
import com.dosth.backend.dynamic.*;
import com.dosth.backend.service.CustomerBookingService;
import com.dosth.backend.admin.AdminTestSupport;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.http.MediaType;
import java.math.BigDecimal;
import java.util.*;
import static org.mockito.Mockito.*;
import static org.assertj.core.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
@TestPropertySource(properties={"dynamic.booking.quote-policy-approved=true","dynamic.booking.quote-ttl=PT5M","dynamic.booking.pricing-approved=true","dynamic.booking.confirmation-policy-approved=true","helper.workflows.enabled=true","helper.workflows.policy-approved=true","helper.workflows.automatic-dispatch=true","helper.workflows.radius-meters=5000","helper.workflows.radius-expansion=2","helper.workflows.batch-size=10","helper.workflows.max-attempts=3","helper.workflows.offer-timeout=60s","helper.workflows.travel-buffer=15m","helper.workflows.scheduled-lead-time=24h","helper.workflows.overtime-timeout=5m","spring.rabbitmq.listener.simple.auto-startup=false"})
class BookingConfirmationIntegrationTest extends CatalogApiTestSupport {
 @Autowired BookingQuoteService quotes;@Autowired BookingConfirmationService confirmations;@Autowired ServiceConfigurationManagement configs;@MockitoBean DirectBookingEligibility directEligibility;@MockitoSpyBean CustomerBookingService legacy;@MockitoSpyBean DynamicBookingClock time;
 record Fixture(long customer,String token,BookingQuoteService.Quote quote){}
 record DirectFixture(long customer,String token,BookingQuoteService.Quote quote,long selectedHelper){}
 private Fixture fixture() throws Exception{
  long c=category(true),t=task(c,true);configs.draft(admin,c,t,new ServiceConfigurationManagement.Draft("HOURLY",json.readTree("{\"currency\":\"INR\",\"duration\":{\"minimum\":1,\"maximum\":4,\"step\":0.5,\"defaultValue\":1,\"unitLabel\":\"hours\"},\"fields\":[]}"),true,false,null,null,0));long rev=db.queryForObject("SELECT r.id FROM service_configuration_revisions r JOIN service_configurations s ON s.id=r.configuration_id WHERE s.task_id=?",Long.class,t);configs.publish(admin,c,t,rev,1);
  long customer=AdminTestSupport.createCustomerUser(db,"ACTIVE");String bearer=AdminTestSupport.generateToken(encoder,issuer,appAudience,customer,"CUSTOMER");var draft=json.readTree("{\"categoryId\":"+c+",\"taskId\":"+t+",\"schemaVersion\":1,\"durationHours\":1.5,\"fieldValues\":{}}");return new Fixture(customer,bearer,quotes.create(customer,new BookingQuoteService.Request(draft,"INSTANT","Isolated address",new BigDecimal("20"),new BigDecimal("85"),null,null)));
 }
 private DirectFixture directFixture() throws Exception {
  long c=category(true),t=task(c,true);configs.draft(admin,c,t,new ServiceConfigurationManagement.Draft("HOURLY",json.readTree("{\"currency\":\"INR\",\"duration\":{\"minimum\":1,\"maximum\":4,\"step\":0.5,\"defaultValue\":1,\"unitLabel\":\"hours\"},\"fields\":[]}"),true,false,null,null,0));long rev=db.queryForObject("SELECT r.id FROM service_configuration_revisions r JOIN service_configurations s ON s.id=r.configuration_id WHERE s.task_id=?",Long.class,t);configs.publish(admin,c,t,rev,1);
  long customer=AdminTestSupport.createCustomerUser(db,"ACTIVE"),helper=AdminTestSupport.createHelperUser(db,"APPROVED");db.update("INSERT INTO helper_categories(helper_id,category_id) VALUES (?,?)",helper,c);
  String bearer=AdminTestSupport.generateToken(encoder,issuer,appAudience,customer,"CUSTOMER");var draft=json.readTree("{\"categoryId\":"+c+",\"taskId\":"+t+",\"schemaVersion\":1,\"durationHours\":1.5,\"fieldValues\":{}}");
  return new DirectFixture(customer,bearer,quotes.create(customer,new BookingQuoteService.Request(draft,"INSTANT","Isolated direct address",new BigDecimal("20"),new BigDecimal("85"),null,null,"DIRECT",helper)),helper);
 }
 @Test void confirmationReusesBookingAndDurableDispatchAndReturnsOriginalReceipt() throws Exception{
  var f=fixture();String body="{\"quoteId\":\""+f.quote().quoteId()+"\",\"idempotencyKey\":\"stable-key\"}";
  var first=api.perform(post("/api/v1/bookings/confirm").header("Authorization","Bearer "+f.token()).contentType(MediaType.APPLICATION_JSON).content(body)).andExpect(status().isOk()).andReturn();
  var second=api.perform(post("/api/v1/bookings/confirm").header("Authorization","Bearer "+f.token()).contentType(MediaType.APPLICATION_JSON).content(body)).andExpect(status().isOk()).andReturn();assertThat(second.getResponse().getContentAsString()).isEqualTo(first.getResponse().getContentAsString());long id=json.readTree(first.getResponse().getContentAsString()).path("bookingId").asLong();
  assertThat(db.queryForObject("SELECT count(*) FROM booking_items WHERE booking_id=?",Integer.class,id)).isEqualTo(1);assertThat(db.queryForObject("SELECT count(*) FROM booking_events WHERE booking_id=? AND event_type='booking.created'",Integer.class,id)).isEqualTo(1);assertThat(db.queryForObject("SELECT count(*) FROM outbox WHERE aggregate_id=? AND event_type='dispatch.work'",Integer.class,id)).isGreaterThanOrEqualTo(1);assertThat(db.queryForObject("SELECT state FROM dynamic_booking_quotes WHERE id=?",String.class,UUID.fromString(f.quote().quoteId()))).isEqualTo("CONSUMED");verify(legacy,times(1)).createBooking(eq(f.customer()),any());
 }
 @Test void directConfirmationRetainsTheQuotedHelperSeparatelyFromTheAcceptedHelper() throws Exception {
  var f=directFixture();String body="{\"quoteId\":\""+f.quote().quoteId()+"\",\"idempotencyKey\":\"direct-helper-selection\"}";
  var response=api.perform(post("/api/v1/bookings/confirm").header("Authorization","Bearer "+f.token()).contentType(MediaType.APPLICATION_JSON).content(body))
      .andExpect(status().isOk()).andReturn();var payload=json.readTree(response.getResponse().getContentAsString());long id=payload.path("bookingId").asLong();
  assertThat(payload.path("assignmentMode").asText()).isEqualTo("DIRECT");assertThat(payload.path("selectedHelperId").asLong()).isEqualTo(f.selectedHelper());
  var stored=db.queryForMap("SELECT assignment_mode,selected_helper_id,helper_id FROM bookings WHERE id=?",id);
  assertThat(stored.get("assignment_mode")).isEqualTo("DIRECT");assertThat(((Number)stored.get("selected_helper_id")).longValue()).isEqualTo(f.selectedHelper());assertThat(stored.get("helper_id")).isNull();
  var context=json.readTree(db.queryForObject("SELECT context_snapshot FROM dynamic_booking_quotes WHERE id=?",String.class,UUID.fromString(f.quote().quoteId())));
  assertThat(context.path("selectedHelperId").asLong()).isEqualTo(f.selectedHelper());verify(legacy,times(1)).createBooking(eq(f.customer()),any());
 }
 @Test void failedTransactionLeavesQuoteReusableAndNoBooking() throws Exception{
  var f=fixture();long before=db.queryForObject("SELECT count(*) FROM bookings",Long.class);doAnswer(call->{call.callRealMethod();throw new IllegalStateException("Synthetic post-create failure");}).when(legacy).createBooking(eq(f.customer()),any());
  var request=new BookingConfirmationService.Request(UUID.fromString(f.quote().quoteId()),"retry-key");assertThatThrownBy(()->confirmations.confirm(f.customer(),request)).isInstanceOf(IllegalStateException.class);assertThat(db.queryForObject("SELECT count(*) FROM bookings",Long.class)).isEqualTo(before);assertThat(db.queryForObject("SELECT state FROM dynamic_booking_quotes WHERE id=?",String.class,request.quoteId())).isEqualTo("OPEN");assertThat(db.queryForObject("SELECT count(*) FROM dynamic_booking_confirmations WHERE quote_id=?",Integer.class,request.quoteId())).isZero();reset(legacy);var result=confirmations.confirm(f.customer(),request);assertThat(result.bookingId()).isPositive();
 }
 @Test void keyConflictAndCrossCustomerCannotCreateExtraBookings() throws Exception{
  var a=fixture();var b=fixture();confirmations.confirm(a.customer(),new BookingConfirmationService.Request(UUID.fromString(a.quote().quoteId()),"one-key"));
  assertThatThrownBy(()->confirmations.confirm(a.customer(),new BookingConfirmationService.Request(UUID.fromString(b.quote().quoteId()),"one-key"))).isInstanceOf(com.dosth.backend.common.exception.ApiException.class);
  assertThatThrownBy(()->confirmations.confirm(b.customer(),new BookingConfirmationService.Request(UUID.fromString(a.quote().quoteId()),"other-key"))).isInstanceOf(com.dosth.backend.common.exception.ApiException.class);
 }
 private java.util.List<Integer> race(Fixture f,String first,String second) throws Exception{
  var ready=new java.util.concurrent.CountDownLatch(2);var start=new java.util.concurrent.CountDownLatch(1);var pool=java.util.concurrent.Executors.newFixedThreadPool(2);var futures=new java.util.ArrayList<java.util.concurrent.Future<Integer>>();
  try{
   for(String key:java.util.List.of(first,second))futures.add(pool.submit(()->{ready.countDown();if(!start.await(10,java.util.concurrent.TimeUnit.SECONDS))throw new IllegalStateException("Barrier timeout");try{confirmations.confirm(f.customer(),new BookingConfirmationService.Request(UUID.fromString(f.quote().quoteId()),key));return 200;}catch(com.dosth.backend.common.exception.ApiException e){return e.getStatus().value();}}));
   assertThat(ready.await(10,java.util.concurrent.TimeUnit.SECONDS)).isTrue();start.countDown();var result=new java.util.ArrayList<Integer>();for(var future:futures)result.add(future.get(30,java.util.concurrent.TimeUnit.SECONDS));return result;
  }finally{start.countDown();pool.shutdownNow();pool.awaitTermination(10,java.util.concurrent.TimeUnit.SECONDS);}
 }
 @Test void concurrentSameKeyCreatesOneBooking() throws Exception{
  var f=fixture();assertThat(race(f,"same-key","same-key")).containsExactlyInAnyOrder(200,200);assertThat(db.queryForObject("SELECT count(*) FROM dynamic_booking_confirmations WHERE quote_id=?",Integer.class,UUID.fromString(f.quote().quoteId()))).isEqualTo(1);verify(legacy,times(1)).createBooking(eq(f.customer()),any());
 }
 @Test void concurrentDifferentKeysCannotConsumeQuoteTwice() throws Exception{
  var f=fixture();assertThat(race(f,"key-a","key-b")).containsExactlyInAnyOrder(200,409);verify(legacy,times(1)).createBooking(eq(f.customer()),any());
 }
 @Test void committedReceiptSurvivesQuoteExpiryAndFinancialSnapshotCannotChange() throws Exception{
  var f=fixture();var request=new BookingConfirmationService.Request(UUID.fromString(f.quote().quoteId()),"response-lost");var first=confirmations.confirm(f.customer(),request);doReturn(f.quote().expiresAt().plusSeconds(1)).when(time).now();assertThat(confirmations.confirm(f.customer(),request)).isEqualTo(first);assertThatThrownBy(()->db.update("UPDATE dynamic_booking_confirmations SET financial_snapshot='{}' WHERE quote_id=?",request.quoteId())).isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);verify(legacy,times(1)).createBooking(eq(f.customer()),any());
 }
 @Test void newJsonEndpointsReturnControlledUnsupportedMedia() throws Exception{
  for(String path:java.util.List.of("/api/v1/bookings/quote","/api/v1/bookings/confirm"))api.perform(post(path).header("Authorization","Bearer "+customerToken()).contentType(MediaType.TEXT_PLAIN).content("{}" )).andExpect(status().isUnsupportedMediaType()).andExpect(jsonPath("$.code").value("UNSUPPORTED_MEDIA_TYPE"));
 }
}
