package com.dosth.backend.helpermobile;

import com.dosth.backend.service.*;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.transaction.support.TransactionTemplate;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.awaitility.Awaitility.await;

/** Force database lock waits rather than assuming that two scheduled tasks overlap. */
class HelperNotificationConcurrencyIntegrationTest extends HelperNotificationGenerationIntegrationTest {
    @Autowired BookingAssignmentLifecycle lifecycle;
    @Autowired HelperWorkflowActor actors;
    @BeforeEach void deferPreviousFixtures(){
        jdbc.update("UPDATE notifications SET helper_next_attempt_at=now()+interval '1 day' WHERE status='PENDING'");
    }
    JwtAuthenticationToken auth(long id,String role){
        return new JwtAuthenticationToken(Jwt.withTokenValue("synthetic").header("alg","HS256")
            .subject(Long.toString(id)).expiresAt(Instant.now().plusSeconds(600)).build(),List.of(new SimpleGrantedAuthority("ROLE_"+role)));
    }
    void device(){jdbc.update("INSERT INTO helper_notification_devices(installation_id,user_id,platform,provider_token,active) VALUES (?,?,'ANDROID',?,true)",UUID.randomUUID(),helper,"p9-"+UUID.randomUUID());}
    long notification(){long event=emitGeneration("booking.assigned",helper,0);worker.consume(event);return event;}
    void blocked(String application){
        await().atMost(java.time.Duration.ofSeconds(10)).untilAsserted(()->
            assertThat(jdbc.queryForObject("SELECT EXISTS(SELECT 1 FROM pg_stat_activity WHERE datname=current_database() AND application_name=? AND cardinality(pg_blocking_pids(pid))>0)",Boolean.class,application)).isTrue());
    }
    @RepeatedTest(20) void deliveryFinishesBeforeWaitingCancellationCanCommit()throws Exception{
        device();long event=notification();var entered=new CountDownLatch(1);var release=new CountDownLatch(1);
        when(gateway.send(anyString(),any())).thenAnswer(call->{entered.countDown();assertThat(release.await(15,TimeUnit.SECONDS)).isTrue();return "synthetic-receipt";});
        String app="p9-cancel-"+UUID.randomUUID();
        try(var pool=Executors.newFixedThreadPool(2)){
            var delivered=pool.submit(()->push.deliverOne());
            try{
                assertThat(entered.await(10,TimeUnit.SECONDS)).isTrue();
                var cancelled=pool.submit(()->new TransactionTemplate(transactions).execute(tx->{
                    jdbc.queryForObject("SELECT set_config('application_name',?,true)",String.class,app);
                    return lifecycle.cancel(auth(customer,"CUSTOMER"),booking,"Changed plans",0,"NORMAL");
                }));
                blocked(app);release.countDown();
                assertThat(delivered.get(15,TimeUnit.SECONDS)).isTrue();
                assertThat(cancelled.get(15,TimeUnit.SECONDS).status()).isEqualTo("CANCELLED");
            }finally{release.countDown();}
        }
        assertThat(jdbc.queryForObject("SELECT status::text FROM notifications WHERE helper_outbox_id=?",String.class,event)).isEqualTo("SENT");
        verify(gateway,times(1)).send(anyString(),any());
    }
    @RepeatedTest(20) void committedReassignmentPreventsWaitingRetryFromDelivering()throws Exception{
        device();long event=notification();String app="p9-retry-"+UUID.randomUUID();
        try(var pool=Executors.newSingleThreadExecutor()){
            Future<Boolean> delivery=new TransactionTemplate(transactions).execute(tx->{
                actors.participant(auth(helper,"HELPER"),true);
                jdbc.queryForList("SELECT id FROM bookings WHERE id=? FOR UPDATE",booking);
                var future=pool.submit(()->new TransactionTemplate(transactions).execute(t->{
                    jdbc.queryForObject("SELECT set_config('application_name',?,true)",String.class,app);
                    return push.deliverOne();
                }));
                blocked(app);
                lifecycle.cancel(auth(helper,"HELPER"),booking,"Cannot attend",0,"NORMAL");
                jdbc.update("UPDATE bookings SET helper_id=?,status='ASSIGNED' WHERE id=?",other,booking);
                return future;
            });
            assertThat(delivery.get(15,TimeUnit.SECONDS)).isTrue();
        }
        assertThat(jdbc.queryForObject("SELECT status::text FROM notifications WHERE helper_outbox_id=?",String.class,event)).isEqualTo("FAILED");
        assertThat(jdbc.queryForObject("SELECT assignment_generation FROM bookings WHERE id=?",Integer.class,booking)).isEqualTo(1);
        verifyNoInteractions(gateway);
        assertThatThrownBy(()->jobs.details(auth(helper,"HELPER"),booking)).isInstanceOf(com.dosth.backend.common.exception.ApiException.class);
    }
    @RepeatedTest(20) void competingConsumersAndPushWorkersAreIdempotent()throws Exception{
        device();long event=emitGeneration("booking.assigned",helper,0);
        when(gateway.send(anyString(),any())).thenReturn("synthetic-receipt");
        try(var pool=Executors.newFixedThreadPool(2)){
            var go=new CountDownLatch(1);
            var a=pool.submit(()->{go.await();worker.consume(event);return true;});
            var b=pool.submit(()->{go.await();worker.consume(event);return true;});
            go.countDown();a.get(15,TimeUnit.SECONDS);b.get(15,TimeUnit.SECONDS);
            var pushGo=new CountDownLatch(1);
            var x=pool.submit(()->{pushGo.await();return push.deliverOne();});
            var y=pool.submit(()->{pushGo.await();return push.deliverOne();});
            pushGo.countDown();assertThat(List.of(x.get(15,TimeUnit.SECONDS),y.get(15,TimeUnit.SECONDS))).containsExactlyInAnyOrder(true,false);
        }
        assertThat(jdbc.queryForObject("SELECT count(*) FROM notifications WHERE helper_outbox_id=?",Integer.class,event)).isEqualTo(1);
        verify(gateway,times(1)).send(anyString(),any());
    }
    @RepeatedTest(20) void retryWindowAndExhaustionCannotBeBypassedByDuplicateConsumption(){
        long event=emitGeneration("booking.assigned",helper,0);
        jdbc.update("UPDATE outbox SET available_at=now()+interval '1 hour' WHERE id=?",event);
        worker.consume(event);
        assertThat(jdbc.queryForObject("SELECT helper_consumed_at IS NULL FROM outbox WHERE id=?",Boolean.class,event)).isTrue();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM notifications WHERE helper_outbox_id=?",Integer.class,event)).isZero();
        for(int n=0;n<5;n++)worker.deliveryFailed(event);
        worker.consume(event);
        assertThat(jdbc.queryForObject("SELECT status::text FROM outbox WHERE id=?",String.class,event)).isEqualTo("FAILED");
        assertThat(jdbc.queryForObject("SELECT helper_delivery_attempts FROM outbox WHERE id=?",Integer.class,event)).isEqualTo(5);
        worker.retry(event);worker.consume(event);worker.consume(event);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM notifications WHERE helper_outbox_id=?",Integer.class,event)).isEqualTo(1);
    }
    @RepeatedTest(40) void withdrawalAndConsumptionRespectCommitOrRollback(RepetitionInfo repetition)throws Exception{
        boolean rollback=repetition.getCurrentRepetition()%2==0;
        long attempt=jdbc.queryForObject("INSERT INTO helper_dispatch_attempts(booking_id,attempt_number,radius_meters,status,expires_at) VALUES (?,1,1000,'OPEN',now()+interval '5 minutes') RETURNING id",Long.class,booking);
        for(long user:List.of(helper,other))jdbc.update("INSERT INTO helper_job_offers(attempt_id,booking_id,helper_id,status,created_at,expires_at,assignment_generation) VALUES (?,?,?,'PENDING',now(),now()+interval '5 minutes',0)",attempt,booking,user);
        long event=emitGeneration("dispatch.request",helper,0);String app="p9-withdraw-"+UUID.randomUUID();
        try(var pool=Executors.newSingleThreadExecutor()){
            Future<Boolean> consumed=new TransactionTemplate(transactions).execute(tx->{
                jdbc.queryForList("SELECT id FROM bookings WHERE id=? FOR UPDATE",booking);
                events.withdrawOffers(booking,null,Instant.now());
                var future=pool.submit(()->new TransactionTemplate(transactions).execute(t->{
                    jdbc.queryForObject("SELECT set_config('application_name',?,true)",String.class,app);worker.consume(event);return true;
                }));
                blocked(app);if(rollback)tx.setRollbackOnly();return future;
            });
            assertThat(consumed.get(15,TimeUnit.SECONDS)).isTrue();
        }
        assertThat(jdbc.queryForObject("SELECT count(*) FROM helper_job_offers WHERE booking_id=? AND status='PENDING'",Integer.class,booking)).isEqualTo(rollback?2:0);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM outbox WHERE aggregate_id=? AND event_type='dispatch.withdrawn'",Integer.class,booking)).isEqualTo(rollback?0:2);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM notifications WHERE helper_outbox_id=?",Integer.class,event)).isEqualTo(rollback?1:0);
    }
}
