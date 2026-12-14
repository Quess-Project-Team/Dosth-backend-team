package com.dosth.backend.helpermobile;

import com.dosth.backend.common.exception.ApiException;
import com.dosth.backend.dto.HelperMobileDtos.*;
import com.dosth.backend.service.*;
import java.math.BigDecimal;
import java.time.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.doReturn;

/** Re-executes inherited fan-out/acceptance safeguards with the approved lifecycle activated. */
class BookingReassignmentIntegrationTest extends HelperFanoutIntegrationTest {
    @DynamicPropertySource static void approvedPolicy(DynamicPropertyRegistry r){
        r.add("spring.flyway.init-sqls", () -> java.util.List.of(
            "CREATE EXTENSION IF NOT EXISTS postgis WITH SCHEMA public"));
        r.add("helper.workflows.lifecycle.enabled",()->true);r.add("helper.workflows.lifecycle.policy-approved",()->true);
        r.add("helper.workflows.lifecycle.max-reassignments",()->3);r.add("helper.workflows.lifecycle.max-search-duration",()->"300s");
        r.add("helper.workflows.lifecycle.delay-waiver-threshold",()->"900s");r.add("helper.workflows.lifecycle.arrival-radius-meters",()->100);
        r.add("helper.workflows.lifecycle.max-accuracy-meters",()->50);r.add("helper.workflows.lifecycle.max-location-age",()->"60s");
        r.add("helper.workflows.lifecycle.no-show-wait",()->"900s");r.add("helper.workflows.lifecycle.free-cancellation-window",()->"120s");
        r.add("helper.workflows.lifecycle.assigned-fee",()->20);r.add("helper.workflows.lifecycle.en-route-fee",()->30);r.add("helper.workflows.lifecycle.arrived-fee",()->50);
    }
    @Autowired BookingAssignmentLifecycle lifecycle;
    @Autowired HelperBookingViewService views;
    @Autowired HelperNotificationAudience audience;
    @MockitoSpyBean(name="helperMobileClock") Clock testClock;
    @Autowired org.springframework.transaction.PlatformTransactionManager transactions;
    @Autowired org.springframework.data.redis.core.StringRedisTemplate redis;
    long assign()throws Exception{long h=helper();openRound();dispatch.accept(auth(h,"HELPER"),booking);return h;}
    Instant assignmentTime(){return jdbc.queryForObject("SELECT assigned_at FROM bookings WHERE id=?",java.sql.Timestamp.class,booking).toInstant();}
    void time(Instant now,long helper){doReturn(now).when(testClock).instant();presence.online(helper,now);}

    @ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource({"HELPER,false","HELPER,true","CUSTOMER,false","CUSTOMER,true"})
    void generationCancellationInvalidatesOnlyCommittedOtp(String role,boolean rollback)throws Exception{
        long helper=assign();var owner=auth(customer,"CUSTOMER");
        jobs.enRoute(auth(helper,"HELPER"),booking);jobs.arrived(auth(helper,"HELPER"),booking);
        var code=jobs.confirmReadiness(owner,booking,0);
        String pattern="dosth:helper-mobile:test:"+HelperWorkflowTestMigrations.SCHEMA+"_fanout:job-otp:display:"+booking+":*";
        // The shared fixture configures the prefix independently of the datasource schema.
        var copies=redis.keys(pattern);assertThat(copies).hasSize(1);
        String display=copies.iterator().next();
        new org.springframework.transaction.support.TransactionTemplate(transactions).executeWithoutResult(tx->{
            lifecycle.cancel(role.equals("HELPER")?auth(helper,"HELPER"):owner,booking,"Cannot attend",0,"EXCEPTIONAL");
            assertThat(redis.hasKey(display)).isTrue();
            if(rollback)tx.setRollbackOnly();
        });
        assertThat(redis.hasKey(display)).isEqualTo(rollback);
        if(rollback){
            assertThat(jobs.getOrIssueStartOtp(owner,booking)).isEqualTo(code);
            assertThat(lifecycle.generation(booking)).isZero();
            assertThat(jdbc.queryForObject("SELECT count(*) FROM helper_booking_reservations WHERE booking_id=? AND released_at IS NULL",Integer.class,booking)).isEqualTo(1);
        }else{
            assertThat(jdbc.queryForObject("SELECT start_otp_hash FROM job_sessions WHERE booking_id=?",String.class,booking)).isNull();
            lifecycle.cancel(role.equals("HELPER")?auth(helper,"HELPER"):owner,booking,"Retry",0,"EXCEPTIONAL");
        }
    }

    @Test void reassignmentCommitRetainsTheNewGenerationsEncryptedOtp()throws Exception{
        long first=helper(),second=helper();openRound();dispatch.accept(auth(first,"HELPER"),booking);
        var owner=auth(customer,"CUSTOMER");jobs.enRoute(auth(first,"HELPER"),booking);jobs.arrived(auth(first,"HELPER"),booking);jobs.confirmReadiness(owner,booking,0);
        String pattern="dosth:helper-mobile:test:"+HelperWorkflowTestMigrations.SCHEMA+"_fanout:job-otp:display:"+booking+":*";
        var oldCopies=redis.keys(pattern);assertThat(oldCopies).hasSize(1);
        String old=oldCopies.iterator().next();
        var fresh=new org.springframework.transaction.support.TransactionTemplate(transactions).execute(tx->{
            lifecycle.cancel(auth(first,"HELPER"),booking,"Cannot attend",0,"EXCEPTIONAL");
            openRound();dispatch.accept(auth(second,"HELPER"),booking);
            jobs.enRoute(auth(second,"HELPER"),booking);jobs.arrived(auth(second,"HELPER"),booking);
            var issued=jobs.confirmReadiness(owner,booking,1);
            assertThat(redis.hasKey(old)).isTrue();assertThat(redis.keys(pattern)).hasSize(2);
            return issued;
        });
        assertThat(redis.hasKey(old)).isFalse();assertThat(redis.keys(pattern)).hasSize(1);
        assertThat(jobs.getOrIssueStartOtp(owner,booking)).isEqualTo(fresh);
        assertThat(lifecycle.generation(booking)).isEqualTo(1);
    }

    @Test void reassignmentPreservesIdentityReoffersAlternativesAndInvalidatesOldState()throws Exception{
        long first=helper(),second=helper();helper();openRound();dispatch.accept(auth(first,"HELPER"),booking);
        jobs.enRoute(auth(first,"HELPER"),booking);jobs.arrived(auth(first,"HELPER"),booking);
        var oldOtp=jobs.confirmReadiness(auth(customer,"CUSTOMER"),booking,0);
        var cancelled=lifecycle.cancel(auth(first,"HELPER"),booking,"Unable to continue",0,"EXCEPTIONAL");
        assertThat(cancelled.id()).isEqualTo(booking);assertThat(cancelled.status()).isEqualTo("SEARCHING");assertThat(cancelled.assignmentGeneration()).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT start_otp_hash FROM job_sessions WHERE booking_id=?",String.class,booking)).isNull();
        assertThat(jdbc.queryForObject("SELECT released_at IS NOT NULL FROM helper_booking_reservations WHERE booking_id=?",Boolean.class,booking)).isTrue();
        assertThat(audience.validGeneration(customer,booking,"booking.assigned",0)).isFalse();
        lifecycle.cancel(auth(first,"HELPER"),booking,"Retry",0,"EXCEPTIONAL");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM booking_assignment_history WHERE booking_id=? AND status='CANCELLED'",Integer.class,booking)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM cancellations WHERE booking_id=?",Integer.class,booking)).isZero();
        openRound();
        assertThat(jdbc.queryForList("SELECT helper_id FROM helper_job_offers WHERE booking_id=? AND assignment_generation=1",Long.class,booking)).contains(second).doesNotContain(first);
        dispatch.accept(auth(second,"HELPER"),booking);
        assertThat(jdbc.queryForObject("SELECT helper_id FROM helper_booking_reservations WHERE booking_id=? AND released_at IS NULL",Long.class,booking)).isEqualTo(second);
        jobs.enRoute(auth(second,"HELPER"),booking);
        assertThat(views.render(auth(customer,"CUSTOMER"),jobs.details(auth(customer,"CUSTOMER"),booking)).displayState()).isEqualTo("EN_ROUTE");
        assertThatThrownBy(()->jobs.start(auth(second,"HELPER"),booking,oldOtp.code())).isInstanceOf(ApiException.class);
        assertThatThrownBy(()->jobs.start(auth(first,"HELPER"),booking,oldOtp.code())).isInstanceOf(ApiException.class);
        jobs.arrived(auth(second,"HELPER"),booking);var fresh=jobs.confirmReadiness(auth(customer,"CUSTOMER"),booking,1);
        assertThat(jdbc.queryForObject("SELECT assignment_generation FROM job_sessions WHERE booking_id=?",Integer.class,booking)).isEqualTo(1);
        assertThat(jobs.start(auth(second,"HELPER"),booking,fresh.code()).status()).isEqualTo("STARTED");
        assertThatThrownBy(()->lifecycle.cancel(auth(customer,"CUSTOMER"),booking,"After start",1,"NORMAL")).isInstanceOf(ApiException.class);
    }
    @Test void threeReassignmentsExcludeAllCancellingHelpersAndThenCloseFree()throws Exception{
        for(int n=0;n<4;n++)helper();openRound();
        for(int generation=0;generation<4;generation++){
            long h=helpers.get(generation);dispatch.accept(auth(h,"HELPER"),booking);
            var result=lifecycle.cancel(auth(h,"HELPER"),booking,"Cannot attend",generation,"NORMAL");
            assertThat(result.cancellationFee()).isZero();
            if(generation<3){assertThat(result.status()).isEqualTo("SEARCHING");openRound();
                assertThat(jdbc.queryForList("SELECT helper_id FROM helper_job_offers WHERE booking_id=? AND assignment_generation=?",Long.class,booking,generation+1)).doesNotContainAnyElementsOf(helpers.subList(0,generation+1));
            }else assertThat(result.status()).isEqualTo("NO_HELPER");
        }
        assertThat(jdbc.queryForObject("SELECT reassignment_count FROM bookings WHERE id=?",Integer.class,booking)).isEqualTo(3);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM bookings WHERE id=?",Integer.class,booking)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM booking_assignment_history WHERE booking_id=? AND status='CANCELLED'",Integer.class,booking)).isEqualTo(4);
    }
    @ParameterizedTest @ValueSource(ints={120,121})
    void assignmentFeeUsesInclusiveServerBoundaryAndIdempotentAssessment(int seconds)throws Exception{
        long h=assign();time(assignmentTime().plusSeconds(seconds),h);
        var result=lifecycle.cancel(auth(customer,"CUSTOMER"),booking,"Customer changed plans",0,"NORMAL");
        assertThat(result.cancellationFee()).isEqualByComparingTo(seconds==120?"0":"20");
        assertThat(lifecycle.cancel(auth(customer,"CUSTOMER"),booking,"Retry",0,"NORMAL").cancellationFee()).isEqualByComparingTo(result.cancellationFee());
        assertThat(jdbc.queryForObject("SELECT count(*) FROM cancellations WHERE booking_id=?",Integer.class,booking)).isEqualTo(1);
    }
    @ParameterizedTest @ValueSource(booleans={false,true})
    void travelAndValidatedArrivalHaveApprovedFees(boolean arrived)throws Exception{
        long h=assign();jobs.enRoute(auth(h,"HELPER"),booking);
        if(arrived)jdbc.update("UPDATE bookings SET validated_arrived_at=now(),arrived_generation=0 WHERE id=?",booking);
        var result=lifecycle.cancel(auth(customer,"CUSTOMER"),booking,"Changed plans",0,"NORMAL");
        assertThat(result.cancellationFee()).isEqualByComparingTo(arrived?"50":"30");
        assertThat(jdbc.queryForObject("SELECT fee_amount FROM cancellations WHERE booking_id=?",BigDecimal.class,booking)).isEqualByComparingTo(arrived?"50":"30");
    }
    @Test void helperUnavailabilityIsAuthoritativeAndClientReasonDoesNotGrantWaiver()throws Exception{
        long h=assign();time(assignmentTime().plusSeconds(121),h);
        assertThatThrownBy(()->lifecycle.verifyWaiver(auth(customer,"CUSTOMER"),booking,0,"PLATFORM_FAILURE","Client assertion")).isInstanceOf(RuntimeException.class);
        var result=lifecycle.cancel(auth(customer,"CUSTOMER"),booking,"PLATFORM_FAILURE",0,"NORMAL");
        assertThat(result.cancellationFee()).isEqualByComparingTo("20");
    }
    @Test void offlineHelperWaivesTheCharge()throws Exception{
        long h=assign();time(assignmentTime().plusSeconds(121),h);presence.offline(h);
        var result=lifecycle.cancel(auth(customer,"CUSTOMER"),booking,"Changed plans",0,"NORMAL");
        assertThat(result.cancellationFee()).isZero();assertThat(result.waiverReason()).isEqualTo("HELPER_UNAVAILABLE");
    }
    @ParameterizedTest @ValueSource(booleans={false,true})
    void etaRuleRequiresReliableCommittedEtaForCurrentGeneration(boolean committed)throws Exception{
        long h=assign();Instant now=assignmentTime().plusSeconds(1200);time(now,h);
        if(committed)jdbc.update("UPDATE bookings SET committed_arrival_eta=?,committed_eta_generation=0 WHERE id=?",java.time.OffsetDateTime.ofInstant(now.minusSeconds(901),ZoneOffset.UTC),booking);
        var result=lifecycle.cancel(auth(customer,"CUSTOMER"),booking,"Delayed Helper",0,"NORMAL");
        assertThat(result.cancellationFee()).isEqualByComparingTo(committed?"0":"20");
    }
    @Test void searchBudgetAndRoundLimitsAreBounded()throws Exception{
        for(int n=0;n<5;n++){openRound();dispatch.timeout(booking);}
        dispatch.dispatch(booking);assertThat(jdbc.queryForObject("SELECT status::text FROM bookings WHERE id=?",String.class,booking)).isEqualTo("NO_HELPER");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM helper_dispatch_attempts WHERE booking_id=?",Integer.class,booking)).isEqualTo(5);
    }
    @Test void cumulativeSearchTimeSurvivesAssignmentAndReassignment()throws Exception{
        long h=assign();lifecycle.cancel(auth(h,"HELPER"),booking,"Cannot attend",0,"NORMAL");
        jdbc.update("UPDATE bookings SET active_search_millis=300000 WHERE id=?",booking);dispatch.dispatch(booking);
        assertThat(jdbc.queryForObject("SELECT status::text FROM bookings WHERE id=?",String.class,booking)).isEqualTo("NO_HELPER");
        assertThat(jdbc.queryForObject("SELECT search_started_at FROM bookings WHERE id=?",java.sql.Timestamp.class,booking)).isNull();
    }
    @Test void noShowRequiresValidatedWaitingPeriodAndFreshNearbyEvidence()throws Exception{
        long h=assign();jobs.enRoute(auth(h,"HELPER"),booking);Instant arrived=assignmentTime();
        jdbc.update("UPDATE bookings SET validated_arrived_at=?,arrived_generation=0 WHERE id=?",OffsetDateTime.ofInstant(arrived,ZoneOffset.UTC),booking);
        time(arrived.plusSeconds(899),h);
        assertThatThrownBy(()->lifecycle.cancel(auth(h,"HELPER"),booking,"Customer absent",0,"CUSTOMER_NO_SHOW")).isInstanceOf(ApiException.class);
        Instant now=arrived.plusSeconds(900);time(now,h);mobile.updateLocation(auth(h,"HELPER"),new LocationRequest(20d,85d,5d,now));
        assertThat(lifecycle.cancel(auth(h,"HELPER"),booking,"Customer absent after waiting",0,"CUSTOMER_NO_SHOW").status()).isEqualTo("SEARCHING");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM booking_lifecycle_incidents WHERE booking_id=? AND incident_type='CUSTOMER_NO_SHOW'",Integer.class,booking)).isEqualTo(1);
    }
    @Test void expiredSearchRejectsAcceptanceAndRecoveryClosesOutstandingOffers()throws Exception{
        long h=helper();openRound();
        time(testClock.instant().plusSeconds(301),h);
        assertThatThrownBy(()->dispatch.accept(auth(h,"HELPER"),booking)).isInstanceOf(ApiException.class);
        lifecycle.recoverExpiredSearches();
        assertThat(jdbc.queryForObject("SELECT status::text FROM bookings WHERE id=?",String.class,booking)).isEqualTo("NO_HELPER");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM helper_job_offers WHERE booking_id=? AND status='PENDING'",Integer.class,booking)).isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM helper_booking_reservations WHERE booking_id=? AND released_at IS NULL",Integer.class,booking)).isZero();
    }
    @Test void verifiedPlatformEvidenceIsAuditedAndGenerationBound()throws Exception{
        long h=assign();time(assignmentTime().plusSeconds(121),h);long admin=user("ADMIN");
        lifecycle.verifyWaiver(auth(admin,"ADMIN"),booking,0,"PLATFORM_FAILURE","Verified infrastructure incident");
        lifecycle.verifyWaiver(auth(admin,"ADMIN"),booking,0,"PLATFORM_FAILURE","Retry");
        assertThat(lifecycle.cancel(auth(customer,"CUSTOMER"),booking,"Cancel",0,"NORMAL").waiverReason()).isEqualTo("PLATFORM_FAILURE");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM booking_cancellation_waivers WHERE booking_id=?",Integer.class,booking)).isEqualTo(1);
    }
}
