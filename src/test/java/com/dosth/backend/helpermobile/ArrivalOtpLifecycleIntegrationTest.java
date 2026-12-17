package com.dosth.backend.helpermobile;

import com.dosth.backend.common.exception.ApiException;
import com.dosth.backend.dto.HelperMobileDtos.LocationRequest;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import static org.assertj.core.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** Real migrated PostgreSQL/PostGIS and Redis; no external location or messaging providers. */
@org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc
class ArrivalOtpLifecycleIntegrationTest extends BookingReassignmentIntegrationTest {
    @org.springframework.test.context.bean.override.mockito.MockitoSpyBean com.dosth.backend.service.HelperWorkflowActor raceActors;
    @org.springframework.test.context.bean.override.mockito.MockitoSpyBean com.dosth.backend.repository.HelperBookingRepository raceBookings;
    @org.junit.jupiter.api.RepeatedTest(10) void cancellationAndVerificationUseCompatibleLockOrder()throws Exception{
        long h=arrive();var code=jobs.confirmReadiness(auth(customer,"CUSTOMER"),booking,0);
        var bookingLocked=new CountDownLatch(1);var helperLocked=new CountDownLatch(1);
        org.mockito.Mockito.doAnswer(call->{
            Object result=call.callRealMethod();
            if(Thread.currentThread().getName().equals("p8-cancel")){
                bookingLocked.countDown();assertThat(helperLocked.await(10,TimeUnit.SECONDS)).isTrue();
            }
            return result;
        }).when(raceBookings).find(booking,true);
        org.mockito.Mockito.doAnswer(call->{
            Object result=call.callRealMethod();
            if(Thread.currentThread().getName().equals("p8-start"))helperLocked.countDown();
            return result;
        }).when(raceActors).serviceStartHelper(org.mockito.ArgumentMatchers.any());
        try(var pool=Executors.newFixedThreadPool(2)){
            var cancel=pool.submit(()->{Thread.currentThread().setName("p8-cancel");try{lifecycle.cancel(auth(customer,"CUSTOMER"),booking,"Changed plans",0,"NORMAL");return true;}catch(ApiException e){return false;}});
            assertThat(bookingLocked.await(10,TimeUnit.SECONDS)).isTrue();
            var start=pool.submit(()->{Thread.currentThread().setName("p8-start");try{jobs.start(auth(h,"HELPER"),booking,code.code());return true;}catch(ApiException e){return false;}});
            assertThat(List.of(cancel.get(20,TimeUnit.SECONDS),start.get(20,TimeUnit.SECONDS))).containsExactlyInAnyOrder(true,false);
        }
        assertThat(jdbc.queryForObject("SELECT status::text FROM bookings WHERE id=?",String.class,booking)).isEqualTo("CANCELLED");
        assertThat(jdbc.queryForObject("SELECT otp_verified_at IS NULL AND started_at IS NULL FROM job_sessions WHERE booking_id=?",Boolean.class,booking)).isTrue();
    }
    @org.springframework.beans.factory.annotation.Autowired org.springframework.test.web.servlet.MockMvc http;
    @org.springframework.beans.factory.annotation.Autowired org.springframework.security.oauth2.jwt.JwtEncoder encoder;
    @org.springframework.beans.factory.annotation.Autowired org.springframework.core.env.Environment environment;
    String token(long id,String role){
        var claims=org.springframework.security.oauth2.jwt.JwtClaimsSet.builder().subject(Long.toString(id))
            .issuer(environment.getRequiredProperty("jwt.issuer")).audience(List.of(environment.getRequiredProperty("jwt.app-audience")))
            .issuedAt(Instant.now()).expiresAt(Instant.now().plusSeconds(600)).claim("token_type","access").claim("roles",List.of(role)).build();
        return encoder.encode(org.springframework.security.oauth2.jwt.JwtEncoderParameters.from(
            org.springframework.security.oauth2.jwt.JwsHeader.with(org.springframework.security.oauth2.jose.jws.MacAlgorithm.HS256).build(),claims)).getTokenValue();
    }
    @Test void arrivalIssuesCustomerOnlyCodeWithoutSeparateReadinessAndPreservesExplicitRegeneration()throws Exception{
        long h=arrive();String customerToken=token(customer,"CUSTOMER"),helperToken=token(h,"HELPER");
        String path="/api/v1/bookings/"+booking;
        http.perform(post(path+"/readiness").header("Authorization","Bearer "+helperToken).contentType("application/json").content("{\"expected_generation\":0}")).andExpect(status().isForbidden());
        var ready=http.perform(get(path+"/start-code").header("Authorization","Bearer "+customerToken))
            .andExpect(status().isOk()).andExpect(header().string("Cache-Control","no-store")).andExpect(jsonPath("$.code").isString()).andReturn();
        String code=new com.fasterxml.jackson.databind.ObjectMapper().readTree(ready.getResponse().getContentAsString()).get("code").asText();
        http.perform(get(path+"/start-code").header("Authorization","Bearer "+customerToken)).andExpect(status().isOk()).andExpect(jsonPath("$.code").value(code));
        http.perform(get(path+"/start-code").header("Authorization","Bearer "+helperToken)).andExpect(status().isForbidden());
        http.perform(post(path+"/readiness").header("Authorization","Bearer "+customerToken).contentType("application/json").content("{\"expected_generation\":0}"))
            .andExpect(status().isOk()).andExpect(jsonPath("$.code").value(code));
        http.perform(post(path+"/start-code/regenerate").header("Authorization","Bearer "+customerToken).contentType("application/json").content("{\"expected_generation\":0}"))
            .andExpect(status().isTooManyRequests()).andExpect(jsonPath("$.code").value("JOB_OTP_REGENERATION_COOLDOWN"));
    }
    @DynamicPropertySource static void otpPolicy(DynamicPropertyRegistry r){
        // Virtual server time exercises DB policy without sleeping through real Redis rate windows.
        r.add("helper.workflows.otp.issue-rate-limit",()->20);
        r.add("helper.workflows.otp.validity",()->"300s");r.add("helper.workflows.otp.regeneration-cooldown",()->"60s");
        r.add("helper.workflows.otp.issuance-window",()->"900s");r.add("helper.workflows.otp.max-issuances",()->4);
    }
    long arrive()throws Exception{long h=assign();jobs.enRoute(auth(h,"HELPER"),booking);jobs.arrived(auth(h,"HELPER"),booking);return h;}
    @Test void readinessRequiresOwnerGenerationAndValidatedArrivalAndPollingNeverIssues()throws Exception{
        long h=assign();jobs.enRoute(auth(h,"HELPER"),booking);
        assertThatThrownBy(()->jobs.getOrIssueStartOtp(auth(customer,"CUSTOMER"),booking)).isInstanceOf(ApiException.class);
        assertThatThrownBy(()->jobs.confirmReadiness(auth(customer,"CUSTOMER"),booking,0)).isInstanceOf(ApiException.class);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM job_sessions WHERE booking_id=?",Integer.class,booking)).isZero();
        jobs.arrived(auth(h,"HELPER"),booking);
        assertThatThrownBy(()->jobs.confirmReadiness(auth(h,"HELPER"),booking,0)).isInstanceOf(ApiException.class);
        assertThatThrownBy(()->jobs.confirmReadiness(auth(user("CUSTOMER"),"CUSTOMER"),booking,0)).isInstanceOf(ApiException.class);
        assertThatThrownBy(()->jobs.confirmReadiness(auth(customer,"CUSTOMER"),booking,1)).isInstanceOf(ApiException.class);
        assertThatThrownBy(()->jobs.confirmReadiness(auth(customer,"CUSTOMER"),booking,null)).isInstanceOf(ApiException.class);
        var code=jobs.confirmReadiness(auth(customer,"CUSTOMER"),booking,0);
        assertThat(code.code()).matches("[0-9]{6}");
        assertThat(jobs.confirmReadiness(auth(customer,"CUSTOMER"),booking,0)).isEqualTo(code);
        try(var pool=Executors.newFixedThreadPool(8)){
            var results=new ArrayList<Future<com.dosth.backend.service.HelperJobService.IssuedOtp>>();
            for(int i=0;i<8;i++)results.add(pool.submit(()->jobs.getOrIssueStartOtp(auth(customer,"CUSTOMER"),booking)));
            for(var result:results)assertThat(result.get(10,TimeUnit.SECONDS)).isEqualTo(code);
        }
        assertThat(jdbc.queryForObject("SELECT otp_issue_count FROM job_sessions WHERE booking_id=?",Integer.class,booking)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT started_at FROM job_sessions WHERE booking_id=?",java.sql.Timestamp.class,booking)).isNull();
        assertThat(jobs.start(auth(h,"HELPER"),booking,code.code()).status()).isEqualTo("STARTED");
        assertThat(jobs.start(auth(h,"HELPER"),booking,code.code()).startedAt()).isNotNull();
        assertThat(jdbc.queryForObject("SELECT otp_verified_at=started_at AND start_otp_hash IS NULL FROM job_sessions WHERE booking_id=?",Boolean.class,booking)).isTrue();
    }
    @ParameterizedTest @ValueSource(strings={"unavailable","radius","accuracy","stale","no_presence","future"})
    void helperSelfDeclaredArrivalDoesNotRequireGpsOrPresence(String failure)throws Exception{
        long h=assign();jobs.enRoute(auth(h,"HELPER"),booking);Instant now=Instant.now().plusSeconds(1);time(now,h);
        if(!failure.equals("unavailable"))mobile.updateLocation(auth(h,"HELPER"),new LocationRequest(failure.equals("radius")?20.01:20d,85d,failure.equals("accuracy")?51d:5d,now));
        if(failure.equals("stale"))time(now.plusSeconds(61),h);
        if(failure.equals("no_presence"))presence.offline(h);
        if(failure.equals("future"))time(now.minusSeconds(1),h);
        assertThat(jobs.arrived(auth(h,"HELPER"),booking).status()).isEqualTo("EN_ROUTE");
        assertThat(jdbc.queryForObject("SELECT validated_arrived_at IS NOT NULL AND arrived_generation=assignment_generation FROM bookings WHERE id=?",Boolean.class,booking)).isTrue();
        assertThat(jdbc.queryForObject("SELECT payload->>'arrival_mode'='HELPER_SELF_DECLARED' AND payload->>'gps_verified'='false' FROM booking_events WHERE booking_id=? AND event_type='job.arrived' ORDER BY occurred_at DESC LIMIT 1",Boolean.class,booking)).isTrue();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM job_sessions WHERE booking_id=?",Integer.class,booking)).isEqualTo(1);
    }
    @Test void onlyAssignedHelperCanSelfDeclareArrival()throws Exception{
        long h=assign();jobs.enRoute(auth(h,"HELPER"),booking);
        assertThatThrownBy(()->jobs.arrived(auth(user("HELPER"),"HELPER"),booking)).isInstanceOf(ApiException.class);
        assertThat(jdbc.queryForObject("SELECT validated_arrived_at FROM bookings WHERE id=?",java.sql.Timestamp.class,booking)).isNull();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM booking_events WHERE booking_id=? AND event_type='job.arrived'",Integer.class,booking)).isZero();
    }
    @Test void arrivalRetryPreservesServerTimestamp()throws Exception{
        long h=arrive();var arrived=jdbc.queryForObject("SELECT validated_arrived_at FROM bookings WHERE id=?",java.sql.Timestamp.class,booking);
        time(arrived.toInstant().plusSeconds(10),h);jobs.arrived(auth(h,"HELPER"),booking);
        assertThat(jdbc.queryForObject("SELECT validated_arrived_at FROM bookings WHERE id=?",java.sql.Timestamp.class,booking)).isEqualTo(arrived);
    }
    @Test void regenerationHasCooldownWindowExpiryAndDoesNotResetFailures()throws Exception{
        long h=arrive();var initial=jobs.confirmReadiness(auth(customer,"CUSTOMER"),booking,0);Instant issued=initial.expiresAt().minusSeconds(300);
        assertThatThrownBy(()->jobs.regenerateStartOtp(auth(customer,"CUSTOMER"),booking,0)).isInstanceOf(ApiException.class);
        String wrong=initial.code().equals("000000")?"000001":"000000";
        assertThatThrownBy(()->jobs.start(auth(h,"HELPER"),booking,wrong)).isInstanceOf(ApiException.class);
        var previous=initial;
        for(int n=1;n<=3;n++){
            time(issued.plusSeconds(n*60L+1),h);var replacement=jobs.regenerateStartOtp(auth(customer,"CUSTOMER"),booking,0);
            assertThat(replacement.expiresAt()).isEqualTo(issued.plusSeconds(n*60L+301));
            assertThatThrownBy(()->jobs.start(auth(h,"HELPER"),booking,initial.code())).isInstanceOf(ApiException.class);
            previous=replacement;
        }
        assertThat(jdbc.queryForObject("SELECT otp_attempt_count FROM job_sessions WHERE booking_id=?",Integer.class,booking)).isEqualTo(4);
        time(issued.plusSeconds(241),h);
        assertThatThrownBy(()->jobs.regenerateStartOtp(auth(customer,"CUSTOMER"),booking,0)).isInstanceOf(ApiException.class);
        time(previous.expiresAt(),h);
        assertThatThrownBy(()->jobs.getOrIssueStartOtp(auth(customer,"CUSTOMER"),booking)).isInstanceOf(ApiException.class);
        assertThatThrownBy(()->jobs.confirmReadiness(auth(customer,"CUSTOMER"),booking,0)).isInstanceOf(ApiException.class);
        time(issued.plusSeconds(901),h);var nextWindow=jobs.regenerateStartOtp(auth(customer,"CUSTOMER"),booking,0);
        assertThat(nextWindow.code()).matches("[0-9]{6}");
        assertThat(jdbc.queryForObject("SELECT otp_attempt_count FROM job_sessions WHERE booking_id=?",Integer.class,booking)).isEqualTo(4);
        assertThat(jdbc.queryForObject("SELECT otp_issue_count FROM job_sessions WHERE booking_id=?",Integer.class,booking)).isEqualTo(1);
    }
    @Test void fifthFailureLocksTheGenerationAndRegenerationCannotUnlockIt()throws Exception{
        long h=arrive();var code=jobs.confirmReadiness(auth(customer,"CUSTOMER"),booking,0);
        String wrong=code.code().equals("000000")?"000001":"000000";
        for(int n=0;n<5;n++)assertThatThrownBy(()->jobs.start(auth(h,"HELPER"),booking,wrong)).isInstanceOf(ApiException.class);
        assertThat(jdbc.queryForObject("SELECT otp_attempt_count FROM job_sessions WHERE booking_id=?",Integer.class,booking)).isEqualTo(5);
        time(code.expiresAt().plusSeconds(1000),h);
        assertThatThrownBy(()->jobs.regenerateStartOtp(auth(customer,"CUSTOMER"),booking,0)).isInstanceOf(ApiException.class);
        assertThatThrownBy(()->jobs.start(auth(h,"HELPER"),booking,code.code())).isInstanceOf(ApiException.class);
        assertThat(jdbc.queryForObject("SELECT started_at FROM job_sessions WHERE booking_id=?",java.sql.Timestamp.class,booking)).isNull();
    }
    @Test void cancellationAndVerificationCannotBothCommit()throws Exception{
        long h=arrive();var code=jobs.confirmReadiness(auth(customer,"CUSTOMER"),booking,0);
        try(var pool=Executors.newFixedThreadPool(2)){
            var go=new CountDownLatch(1);
            Future<Boolean> start=pool.submit(()->{go.await();try{jobs.start(auth(h,"HELPER"),booking,code.code());return true;}catch(ApiException e){return false;}});
            Future<Boolean> cancel=pool.submit(()->{go.await();try{lifecycle.cancel(auth(customer,"CUSTOMER"),booking,"Changed plans",0,"NORMAL");return true;}catch(ApiException e){return false;}});
            go.countDown();assertThat(List.of(start.get(20,TimeUnit.SECONDS),cancel.get(20,TimeUnit.SECONDS))).containsExactlyInAnyOrder(true,false);
        }
        String status=jdbc.queryForObject("SELECT status::text FROM bookings WHERE id=?",String.class,booking);
        assertThat(status).isIn("STARTED","CANCELLED");
        assertThat(jdbc.queryForObject("SELECT otp_verified_at IS NOT NULL FROM job_sessions WHERE booking_id=?",Boolean.class,booking)).isEqualTo(status.equals("STARTED"));
    }
    @Test void serviceStartRollbackRetainsTheActiveCodeAndReservation()throws Exception{
        long h=arrive();var code=jobs.confirmReadiness(auth(customer,"CUSTOMER"),booking,0);
        var reservation=jdbc.queryForMap("SELECT occupied_start,occupied_end FROM helper_booking_reservations WHERE booking_id=? AND released_at IS NULL",booking);
        new org.springframework.transaction.support.TransactionTemplate(transactions).executeWithoutResult(tx->{
            assertThat(jobs.start(auth(h,"HELPER"),booking,code.code()).status()).isEqualTo("STARTED");
            tx.setRollbackOnly();
        });
        assertThat(jdbc.queryForObject("SELECT status::text FROM bookings WHERE id=?",String.class,booking)).isEqualTo("EN_ROUTE");
        assertThat(jdbc.queryForObject("SELECT otp_verified_at IS NULL AND started_at IS NULL AND start_otp_hash IS NOT NULL FROM job_sessions WHERE booking_id=?",Boolean.class,booking)).isTrue();
        assertThat(jdbc.queryForMap("SELECT occupied_start,occupied_end FROM helper_booking_reservations WHERE booking_id=? AND released_at IS NULL",booking)).isEqualTo(reservation);
        assertThat(jobs.getOrIssueStartOtp(auth(customer,"CUSTOMER"),booking)).isEqualTo(code);
        assertThat(jobs.start(auth(h,"HELPER"),booking,code.code()).status()).isEqualTo("STARTED");
    }
}
