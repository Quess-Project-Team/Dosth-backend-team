package com.dosth.backend.helpermobile;

import com.dosth.backend.common.exception.ApiException;
import com.dosth.backend.dto.HelperWorkflowDtos.Event;
import com.dosth.backend.service.*;
import java.time.Instant;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.verifyNoInteractions;

/** Current-schema generation checks complement the unchanged legacy V1-V8 broker/WebSocket coverage. */
@org.springframework.boot.test.context.SpringBootTest
@org.springframework.test.annotation.DirtiesContext(classMode=org.springframework.test.annotation.DirtiesContext.ClassMode.AFTER_CLASS)
@org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable(named="DOSTH_HELPER_MOBILE_TEST_URL",matches="jdbc:postgresql://127\\.0\\.0\\.1:5432/dosth_helper_mobile_test_[a-z0-9_]+")
class HelperNotificationGenerationIntegrationTest {
    @DynamicPropertySource static void lifecyclePolicy(DynamicPropertyRegistry r){
        HelperWorkflowTestMigrations.configure(r,HelperWorkflowTestMigrations.SCHEMA+"_ng");
        BookingReassignmentIntegrationTest.approvedPolicy(r);
        r.add("spring.flyway.locations",()->"classpath:db/migration");
        r.add("helper.workflows.fanout.enabled",()->true);
        r.add("helper.workflows.max-attempts",()->5);r.add("helper.workflows.offer-timeout",()->"30s");
        r.add("helper.messaging.enabled",()->true);r.add("helper.messaging.consumer-enabled",()->false);
        r.add("helper.messaging.namespace",()->"dosth.helper-mobile.test_"+HelperWorkflowTestMigrations.SCHEMA+"_generation");
        r.add("helper.messaging.poll-initial-delay-ms",()->3600000);
    }
    @Autowired HelperJobService jobs;
    @Autowired org.springframework.jdbc.core.JdbcTemplate jdbc;
    @Autowired HelperWorkflowEvents events;
    @Autowired HelperOutboxWorker worker;
    @Autowired HelperPushWorker push;
    @Autowired io.micrometer.core.instrument.MeterRegistry meters;
    @Autowired org.springframework.transaction.PlatformTransactionManager transactions;
    @org.springframework.test.context.bean.override.mockito.MockitoBean HelperPushGateway gateway;
    long customer,helper,other,booking;
    long user(String role){return jdbc.queryForObject("INSERT INTO users(phone,role) VALUES (?,?::user_role) RETURNING id",Long.class,"ng-"+java.util.UUID.randomUUID().toString().substring(0,16),role);}
    @BeforeEach void seed(){
        assertThat(jdbc.queryForObject("SELECT current_database()",String.class)).startsWith("dosth_helper_mobile_test_");
        customer=user("CUSTOMER");helper=user("HELPER");other=user("HELPER");
        for(long h:java.util.List.of(helper,other))jdbc.update("INSERT INTO helper_profiles(user_id,full_name,approval_status) VALUES (?,'Synthetic Notification Helper','APPROVED')",h);
        long category=jdbc.queryForObject("INSERT INTO categories(name) VALUES (?) RETURNING id",Long.class,"ng-"+java.util.UUID.randomUUID());
        booking=jdbc.queryForObject("""
            INSERT INTO bookings(customer_id,helper_id,category_id,booking_type,status,address_text,service_location,estimated_hours,hourly_rate_snapshot,minimum_hours_snapshot,commission_percent_snapshot,estimate_amount)
            VALUES (?,?,?,'INSTANT','ASSIGNED','Synthetic notification address',ST_SetSRID(ST_MakePoint(85,20),4326)::geography,1,300,1,10,300) RETURNING id
            """,Long.class,customer,helper,category);
    }
    @AfterAll static void cleanup(@Autowired HelperBroker broker){broker.deleteTestTopology();}
    @Test void largeRoundWithdrawalIsAtomicIdempotentAndExcludesTheWinner(){
        long attempt=jdbc.queryForObject("INSERT INTO helper_dispatch_attempts(booking_id,attempt_number,radius_meters,status,expires_at) VALUES (?,1,1000,'OPEN',now()+interval '60 seconds') RETURNING id",Long.class,booking);
        jdbc.update("""
            WITH synthetic_users AS (
                INSERT INTO users(phone,role) SELECT ?||g,'HELPER'::user_role FROM generate_series(1,300) g RETURNING id
            ), profiles AS (
                INSERT INTO helper_profiles(user_id,full_name,approval_status) SELECT id,'Synthetic withdrawal Helper','APPROVED'::helper_approval_status FROM synthetic_users RETURNING user_id
            )
            INSERT INTO helper_job_offers(attempt_id,booking_id,helper_id,status,created_at,expires_at,assignment_generation)
            SELECT ?,?,user_id,'PENDING',now(),now()+interval '60 seconds',0 FROM profiles
            ""","bw-"+java.util.UUID.randomUUID().toString().substring(0,8)+"-",attempt,booking);
        long winner=jdbc.queryForObject("SELECT min(helper_id) FROM helper_job_offers WHERE booking_id=?",Long.class,booking);
        var tx=new org.springframework.transaction.support.TransactionTemplate(transactions);
        tx.executeWithoutResult(s->events.withdrawOffers(booking,winner,Instant.now()));
        assertThat(jdbc.queryForObject("SELECT count(*) FROM helper_job_offers WHERE booking_id=? AND status='WITHDRAWN'",Integer.class,booking)).isEqualTo(299);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM outbox WHERE aggregate_id=? AND event_type='dispatch.withdrawn'",Integer.class,booking)).isEqualTo(299);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM outbox WHERE aggregate_id=? AND (payload->>'recipient_user_id')::bigint=?",Integer.class,booking,winner)).isZero();
        tx.executeWithoutResult(s->events.withdrawOffers(booking,null,Instant.now()));
        tx.executeWithoutResult(s->events.withdrawOffers(booking,null,Instant.now()));
        assertThat(jdbc.queryForObject("SELECT count(*) FROM outbox WHERE aggregate_id=? AND event_type='dispatch.withdrawn' AND payload->>'assignment_generation'='0'",Integer.class,booking)).isEqualTo(300);
        jdbc.update("UPDATE helper_job_offers SET status='PENDING' WHERE booking_id=?",booking);
        assertThatThrownBy(()->tx.executeWithoutResult(s->{events.withdrawOffers(booking,null,Instant.now());throw new IllegalStateException("Synthetic rollback");})).isInstanceOf(IllegalStateException.class);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM helper_job_offers WHERE booking_id=? AND status='PENDING'",Integer.class,booking)).isEqualTo(300);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM outbox WHERE aggregate_id=? AND event_type='dispatch.withdrawn'",Integer.class,booking)).isEqualTo(300);
    }
    long emitGeneration(String type,long recipient,int generation){
        events.emit(booking,recipient,type,Instant.now(),generation);
        return jdbc.queryForObject("SELECT max(id) FROM outbox WHERE aggregate_id=? AND aggregate_type='HELPER_MOBILE'",Long.class,booking);
    }
    @Test void staleCustomerEventsAndQueuedPushesCannotCrossAssignments(){
        jdbc.update("UPDATE bookings SET assignment_generation=1 WHERE id=?",booking);
        long stale=emitGeneration("booking.assigned",customer,0);worker.consume(stale);worker.consume(stale);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM notifications WHERE helper_outbox_id=?",Integer.class,stale)).isZero();
        long current=emitGeneration("booking.assigned",customer,1);worker.consume(current);worker.consume(current);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM notifications WHERE helper_outbox_id=?",Integer.class,current)).isEqualTo(1);
        jdbc.update("UPDATE notifications SET helper_next_attempt_at=now()+interval '1 day' WHERE helper_outbox_id<>?",current);
        jdbc.update("UPDATE bookings SET assignment_generation=2 WHERE id=?",booking);
        assertThat(push.deliverOne()).isTrue();
        assertThat(jdbc.queryForObject("SELECT status::text FROM notifications WHERE helper_outbox_id=?",String.class,current)).isEqualTo("FAILED");
        assertThat(jdbc.queryForObject("SELECT last_error FROM notifications WHERE helper_outbox_id=?",String.class,current)).isEqualTo("RECIPIENT_NO_LONGER_ELIGIBLE");
        assertThat(meters.get("helper.workflow.attempts").tags("channel","CONSUMER","outcome","SKIPPED").counter().count()).isPositive();
        verifyNoInteractions(gateway);
    }
    @Test void cancelledHelperReconcilesOfferHistoryWithoutGainingReplacementBookingAccess(){
        jdbc.update("INSERT INTO booking_assignment_history(booking_id,assignment_generation,helper_id,assigned_at,status,ended_at,reason) VALUES (?,0,?,now(),'CANCELLED',now(),'Synthetic cancellation')",booking,helper);
        jdbc.update("UPDATE bookings SET helper_id=?,assignment_generation=1 WHERE id=?",other,booking);
        long id=emitGeneration("assignment.cancelled",helper,0);worker.consume(id);worker.consume(id);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM notifications WHERE helper_outbox_id=? AND user_id=?",Integer.class,id,helper)).isEqualTo(1);
        Event event=new Event(id,helper,booking,"assignment.cancelled",Instant.now(),0);
        assertThat(event.reconcilePath()).isEqualTo("/api/v1/helpers/me/job-requests");
        var principal=new org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken(
            org.springframework.security.oauth2.jwt.Jwt.withTokenValue("synthetic").header("alg","HS256").subject(Long.toString(helper)).expiresAt(Instant.now().plusSeconds(600)).build(),
            java.util.List.of(new org.springframework.security.core.authority.SimpleGrantedAuthority("ROLE_HELPER")));
        assertThatThrownBy(()->jobs.details(principal,booking)).isInstanceOf(ApiException.class);
    }
}
